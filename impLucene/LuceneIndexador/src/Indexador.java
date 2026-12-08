import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Date;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.core.WhitespaceAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KeywordField;
import org.apache.lucene.document.LongField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.IndexWriterConfig.OpenMode;
import org.apache.lucene.index.Term;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

public class Indexador {


  static final int CADA_N_DOCS = 5000;

  private final Path base;
  private final Normalizador normalizador;
  private int indexados = 0;
  private int fallidos = 0;

  Indexador(Path base, Normalizador normalizador) {
    this.base = base;
    this.normalizador = normalizador;
  }

  public static void main(String[] args) throws Exception {
    String uso =
        "java Indexador [-index RUTA_INDICE] [-docs RUTA_DOCS] "
            + "[-config RUTA_CONFIG] [-thesaurus RUTA] [-update]\n\n"
            + "Indexa los documentos en RUTA_DOCS (default: HTMLs2) y crea un índice "
            + "de Lucene en RUTA_INDICE (default: indice2). Aplica las políticas de "
            + "normalización de RUTA_CONFIG (default: config/indexer.conf). "
            + "-thesaurus permite reemplazar el tesauro del archivo de configuración";
    String rutaIndice = "indice2";
    String rutaDocs = "HTMLs2";
    String rutaConfig = "config/indexer.conf";
    String rutaThesaurus = null;
    boolean crear = true;
    for (int i = 0; i < args.length; i++) {
      switch (args[i]) {
        case "-index":
          rutaIndice = args[++i];
          break;
        case "-docs":
          rutaDocs = args[++i];
          break;
        case "-config":
          rutaConfig = args[++i];
          break;
        case "-thesaurus":
          rutaThesaurus = args[++i];
          break;
        case "-update":
          crear = false;
          break;
        case "-create":
          crear = true;
          break;
        case "-h":
        case "-help":
          System.out.println("Uso: " + uso);
          return;
        default:
          throw new IllegalArgumentException("parámetro desconocido " + args[i]);
      }
    }

    final Path dirDocs = Paths.get(rutaDocs);
    if (!Files.isReadable(dirDocs)) {
      System.out.println(
          "El directorio '"
              + dirDocs.toAbsolutePath()
              + "' no existe o no se puede leer, revise la ruta");
      System.exit(1);
    }

    Date inicio = new Date();
    try {
      System.out.println("Indexando en el directorio '" + rutaIndice + "'...");

      Configuracion configuracion = Configuracion.cargar(
          Paths.get(rutaConfig),
          rutaThesaurus == null ? null : Paths.get(rutaThesaurus));
      Normalizador normalizador = new Normalizador(configuracion);
      Directory dir = FSDirectory.open(Paths.get(rutaIndice));
      Analyzer analizador = new WhitespaceAnalyzer();
      IndexWriterConfig iwc = new IndexWriterConfig(analizador);

      if (crear) {
        iwc.setOpenMode(OpenMode.CREATE);
      } else {
        iwc.setOpenMode(OpenMode.CREATE_OR_APPEND);
      }

      iwc.setRAMBufferSizeMB(256.0);

      Indexador indexador = new Indexador(dirDocs, normalizador);
      try (IndexWriter escritor = new IndexWriter(dir, iwc)) {
        indexador.indexarDocs(escritor, dirDocs);

        escritor.forceMerge(1);
      }

      Date fin = new Date();
      try (IndexReader lector = DirectoryReader.open(dir)) {
        System.out.println(
            "Indexados "
                + lector.numDocs()
                + " documentos en "
                + (fin.getTime() - inicio.getTime()) / 1000.0
                + " s ("
                + indexador.fallidos
                + " archivos no se pudieron leer)");
      }
    } catch (IOException e) {
      System.out.println(" error " + e.getClass() + "\n con mensaje: " + e.getMessage());
    }
  }

  void indexarDocs(final IndexWriter escritor, Path ruta) throws IOException {
    if (Files.isDirectory(ruta)) {
      Files.walkFileTree(
          ruta,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path archivo, BasicFileAttributes attrs) {
              if (!archivo.getFileName().toString().endsWith(".txt")) {
                return FileVisitResult.CONTINUE;
              }
              try {
                indexarDoc(escritor, archivo, attrs.lastModifiedTime().toMillis());
              } catch (IOException e) {
                fallidos++;
                System.err.println("No se pudo indexar " + archivo + ": " + e.getMessage());
              }
              return FileVisitResult.CONTINUE;
            }
          });
    } else if (ruta.getFileName().toString().endsWith(".txt")) {
      indexarDoc(escritor, ruta, Files.getLastModifiedTime(ruta).toMillis());
    }
  }

  void indexarDoc(IndexWriter escritor, Path archivo, long modificado) throws IOException {
    Normalizador.Documento normalizado = normalizador.normalizarDocumento(archivo);
    String relativa = Files.isDirectory(base)
        ? base.relativize(archivo).toString()
        : archivo.getFileName().toString();

    Document doc = new Document();

    doc.add(new KeywordField("path", archivo.toString(), Field.Store.YES));

    doc.add(new KeywordField("nombre", archivo.getFileName().toString(), Field.Store.YES));

    doc.add(new LongField("modified", modificado, Field.Store.NO));

    doc.add(new StoredField("relativa", relativa));
    doc.add(new StoredField("url",
        normalizado.url().isEmpty() ? relativa : normalizado.url()));
    doc.add(new StoredField("titulo", normalizado.titulo()));
    doc.add(new StoredField("fecha", normalizado.fecha()));
    doc.add(new StoredField("idioma", normalizado.idioma()));
    doc.add(new StoredField("longitud", normalizado.tokens().size()));

    doc.add(new TextField("contents", String.join(" ", normalizado.tokens()),
        Field.Store.NO));

    if (escritor.getConfig().getOpenMode() == OpenMode.CREATE) {
      escritor.addDocument(doc);
    } else {
      escritor.updateDocument(new Term("path", archivo.toString()), doc);
    }

    indexados++;
    if (indexados % CADA_N_DOCS == 0) {
      System.out.println("[IDX] " + indexados + " documentos indexados");
    }
  }
}
