import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TotalHits;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * Buscador sobre el índice Lucene generado por Indexador.
 *
 * La consulta se normaliza con las mismas políticas que el índice. Los
 * términos de un grupo se combinan con AND y los grupos separados por OR se
 * combinan con OR, igual que el buscador del indexador propio.
 */
public class Buscador {

  public static void main(String[] args) throws Exception {
    String uso =
        "java Buscador [-index RUTA_INDICE] [-config RUTA_CONFIG] "
            + "[-thesaurus RUTA] [-topk N] CONSULTA\n\n"
            + "Busca en el índice Lucene (default: indice2). La consulta se normaliza "
            + "con las políticas de RUTA_CONFIG (default: config/indexer.conf). Los "
            + "términos de cada grupo se combinan con AND y los grupos separados por "
            + "OR con OR.\n"
            + "Ejemplo: java Buscador -index indice2 intervencion estados unidos";

    String rutaIndice = "indice2";
    String rutaConfig = "config/indexer.conf";
    String rutaThesaurus = null;
    int topk = 10;
    StringBuilder consulta = new StringBuilder();

    for (int i = 0; i < args.length; i++) {
      switch (args[i]) {
        case "-index":
          rutaIndice = args[++i];
          break;
        case "-config":
          rutaConfig = args[++i];
          break;
        case "-thesaurus":
          rutaThesaurus = args[++i];
          break;
        case "-topk":
          topk = Integer.parseInt(args[++i]);
          break;
        case "-h":
        case "-help":
          System.out.println("Uso: " + uso);
          return;
        default:
          if (consulta.length() > 0) {
            consulta.append(' ');
          }
          consulta.append(args[i]);
      }
    }

    if (consulta.length() == 0) {
      System.out.println("Uso: " + uso);
      return;
    }
    if (topk < 1) {
      System.err.println("El valor de -topk debe ser mayor que cero");
      return;
    }

    Path ruta = Paths.get(rutaIndice);
    if (!Files.isDirectory(ruta)) {
      System.err.println("No existe el directorio del índice: " + ruta.toAbsolutePath());
      return;
    }

    Configuracion configuracion = Configuracion.cargar(
        Paths.get(rutaConfig),
        rutaThesaurus == null ? null : Paths.get(rutaThesaurus));
    Normalizador normalizador = new Normalizador(configuracion);
    Query query = construirConsulta(consulta.toString(), normalizador);
    if (query == null) {
      System.out.println("La consulta no produjo términos después de la normalización");
      return;
    }

    try (Directory directorio = FSDirectory.open(ruta);
         DirectoryReader lector = DirectoryReader.open(directorio)) {
      IndexSearcher buscador = new IndexSearcher(lector);
      TopDocs resultados = buscador.search(query, topk);
      StoredFields almacenados = lector.storedFields();

      TotalHits total = resultados.totalHits;
      String relacion = total.relation() == TotalHits.Relation.EQUAL_TO ? "" : ">=";
      System.out.println("Consulta: " + consulta);
      System.out.println("Índice: " + ruta.toAbsolutePath());
      System.out.println("Resultados: " + relacion + total.value()
          + " (mostrando " + resultados.scoreDocs.length + ")");
      System.out.println();

      for (ScoreDoc hit : resultados.scoreDocs) {
        Document doc = almacenados.document(hit.doc);
        System.out.printf(Locale.ROOT, "%.4f\t%d\t%s\t%s\t%s\t%s%n",
            hit.score,
            hit.doc,
            valor(doc, "idioma"),
            valor(doc, "fecha"),
            valor(doc, "url"),
            valor(doc, "titulo"));
      }
    } catch (IOException e) {
      System.err.println("No se pudo leer el índice " + ruta.toAbsolutePath()
          + ": " + e.getMessage());
    }
  }

  private static Query construirConsulta(String consulta, Normalizador normalizador) {
    String[] grupos = consulta.split("(?i)\\s+OR\\s+");
    BooleanQuery.Builder exterior = new BooleanQuery.Builder();
    int gruposValidos = 0;

    for (String grupo : grupos) {
      List<String> terminos = normalizador.normalizarTexto(grupo, null);
      if (terminos.isEmpty()) {
        continue;
      }
      BooleanQuery.Builder interior = new BooleanQuery.Builder();
      for (String termino : terminos) {
        interior.add(new TermQuery(new Term("contents", termino)), Occur.MUST);
      }
      exterior.add(interior.build(), Occur.SHOULD);
      gruposValidos++;
    }

    return gruposValidos == 0 ? null : exterior.build();
  }

  private static String valor(Document doc, String campo) {
    String valor = doc.get(campo);
    return valor == null || valor.isEmpty() ? "-" : valor;
  }
}
