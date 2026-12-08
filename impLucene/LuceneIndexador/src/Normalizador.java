import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.tartarus.snowball.ext.EnglishStemmer;
import org.tartarus.snowball.ext.PortugueseStemmer;
import org.tartarus.snowball.ext.SpanishStemmer;

/**
 * Reproduce la normalización de impPropia/normalizar.py para el indexador
 * Lucene. El resultado es la lista de tokens que se indexa en "contents".
 */
public class Normalizador {

  public record Documento(List<String> tokens, String idioma, String url, String titulo,
                          String fecha) {}

  private record Frase(String[] tokens, String canonico) {}

  private record Cabecera(String url, String titulo, String fecha, String cuerpo) {}

  private static final Set<String> CONECTORES =
      Set.of("de", "del", "la", "el", "los", "las", "al", "y", "o");

  private static final Map<String, Integer> MESES = crearMeses();
  private static final String PATRON_MESES = crearPatronMeses();

  private static final Pattern MARCAS = Pattern.compile("\\p{M}+");
  private static final Pattern CORCHETES =
      Pattern.compile("\\[\\d+\\]", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern URL =
      Pattern.compile("https?://\\S+", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern WWW =
      Pattern.compile("www\\.\\S+", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern TIMESTAMP =
      Pattern.compile("\\b\\d{14}\\b", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern CAPTURES =
      Pattern.compile("\\b\\d+\\s+captures?\\b", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern ARCHIVE =
      Pattern.compile("\\b(?:wayback machine|about this capture|save page now|timestamps?)\\b",
          Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern PALABRAS_URL =
      Pattern.compile("\\b(?:https?|www|webarchiveorg)\\b", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern SIGLAS =
      Pattern.compile("\\b(?:[a-z]{1,2}\\.){2,}", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern SIGLAS_ESPACIADAS =
      Pattern.compile("(?<=[a-z]\\.)\\s+(?=[a-z]{1,2}\\.)");

  private static final Pattern FECHA = Pattern.compile(
      "\\b(?:(?<dia>\\d{1,2})\\s+(?:(?:de|del|do|da)\\s+)?(?<mes>" + PATRON_MESES
          + ")\\.?\\s*(?:(?:de|del|do|da)\\s+)?,?\\s*(?<anio>\\d{4})"
          + "|(?<mes2>" + PATRON_MESES + ")\\.?\\s+(?<dia2>\\d{1,2}),?\\s+(?<anio2>\\d{4}))\\b",
      Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern FECHA_ISO =
      Pattern.compile("\\b(?<anio>\\d{4})[/\\-. ](?<mes>\\d{1,2})[/\\-. ](?<dia>\\d{1,2})\\b",
          Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern FECHA_NUMERICA =
      Pattern.compile("\\b(?<a>\\d{1,2})[/\\-. ](?<b>\\d{1,2})[/\\-. ](?<c>\\d{2,4})\\b",
          Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern FECHA_COMPACTA = Pattern.compile(
      "\\b((?:18|19|20)\\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\b",
      Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern RANGO_ANIOS =
      Pattern.compile("\\b((?:18|19|20)\\d{2})((?:18|19|20)\\d{2})\\b",
          Pattern.UNICODE_CHARACTER_CLASS);

  private static final Pattern NUMERO_AGRUPADO = Pattern.compile(
      "(?<![\\w-])\\d{1,3}(?:[.,]\\d{1,3})+(?![\\w-])",
      Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern NUMERO = Pattern.compile(
      "(?<![\\w-])\\d+(?![\\w-])", Pattern.UNICODE_CHARACTER_CLASS);

  private static final Pattern TOKEN =
      Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b|\\b\\d{4}-\\d{4}\\b|<num>|[a-z0-9]+",
          Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern TOKEN_FECHA =
      Pattern.compile("\\d{4}-\\d{2}-\\d{2}|\\d{4}-\\d{4}");

  private final Configuracion cfg;
  private final Set<String> stopwordsEs;
  private final Set<String> stopwordsEn;
  private final Set<String> stopwordsPt;
  private final Set<String> distintivasEs;
  private final Set<String> distintivasEn;
  private final Set<String> distintivasPt;

  private final Map<String, String> thesaurus = new HashMap<>();
  private final Map<String, List<Frase>> frasesPorPrimera = new HashMap<>();

  private final SpanishStemmer stemmerEs = new SpanishStemmer();
  private final EnglishStemmer stemmerEn = new EnglishStemmer();
  private final PortugueseStemmer stemmerPt = new PortugueseStemmer();

  private final Map<String, String> lemasEs = new HashMap<>();
  private final Map<String, String> lemasEn = new HashMap<>();
  private final Map<String, String> lemasPt = new HashMap<>();

  public Normalizador(Configuracion cfg) throws IOException {
    this.cfg = cfg;
    stopwordsEs = cargarStopwords("/stopwords-es.txt");
    stopwordsEn = cargarStopwords("/stopwords-en.txt");
    stopwordsPt = cargarStopwords("/stopwords-pt.txt");

    distintivasEs = new HashSet<>(stopwordsEs);
    Set<String> otrosEs = new HashSet<>(stopwordsEn);
    otrosEs.addAll(stopwordsPt);
    distintivasEs.removeAll(otrosEs);

    distintivasEn = new HashSet<>(stopwordsEn);
    Set<String> otrosEn = new HashSet<>(stopwordsEs);
    otrosEn.addAll(stopwordsPt);
    distintivasEn.removeAll(otrosEn);

    distintivasPt = new HashSet<>(stopwordsPt);
    Set<String> otrosPt = new HashSet<>(stopwordsEs);
    otrosPt.addAll(stopwordsEn);
    distintivasPt.removeAll(otrosPt);

    if (cfg.lematizacion()) {
      cargarLemas(lemasEs, "/lemas-es.tsv");
      cargarLemas(lemasEn, "/lemas-en.tsv");
      cargarLemas(lemasPt, "/lemas-pt.tsv");
    }
    if (cfg.thesaurus()) {
      cargarThesaurus();
    }
  }

  public Documento normalizarDocumento(Path archivo) throws IOException {
    Cabecera cabecera = leerCabecera(leerTexto(archivo));
    String idioma = "auto".equals(cfg.idioma())
        ? detectarIdioma(cabecera.cuerpo)
        : cfg.idioma();
    List<String> tokens = normalizarTexto(cabecera.cuerpo, idioma);
    return new Documento(tokens, idioma, cabecera.url, cabecera.titulo, cabecera.fecha);
  }

  public List<String> normalizarTexto(String texto, String idioma) {
    texto = quitarAcentos(texto.toLowerCase(Locale.ROOT));
    texto = CORCHETES.matcher(texto).replaceAll("");
    if (cfg.limpiezaBoilerplate()) {
      texto = limpiarBoilerplate(texto);
    }
    texto = colapsarSiglas(texto);

    if (idioma == null) {
      idioma = "auto".equals(cfg.idioma()) ? detectarIdioma(texto) : cfg.idioma();
    }
    if (cfg.fechas()) {
      texto = normalizarFechas(texto, idioma);
    }
    texto = normalizarNumeros(texto);

    List<String> tokens = tokenizar(texto);
    Set<String> stopwords = cfg.stopwords() ? stopwordsDe(idioma) : Set.of();
    List<String> resultado = new ArrayList<>();

    for (int i = 0; i < tokens.size(); ) {
      String token = tokens.get(i);
      Frase frase = cfg.thesaurus() ? buscarFrase(tokens, i) : null;
      if (frase != null) {
        resultado.add(frase.canonico);
        i += frase.tokens.length;
        continue;
      }

      i++;
      if ("<num>".equals(token) || TOKEN_FECHA.matcher(token).matches()) {
        resultado.add(token);
        continue;
      }
      if (stopwords.contains(token)) {
        continue;
      }
      if (cfg.thesaurus()) {
        String canonico = thesaurus.get(token);
        if (canonico != null) {
          resultado.add(canonico);
          continue;
        }
      }
      if (token.length() < cfg.longitudMinima()) {
        continue;
      }
      if (cfg.lematizacion() && !"otro".equals(idioma)) {
        token = lematizar(idioma, token);
      } else if (cfg.stemming() && !"otro".equals(idioma)) {
        token = stem(idioma, token);
      }
      if (!token.isEmpty()) {
        resultado.add(token);
      }
    }
    return resultado;
  }

  private Frase buscarFrase(List<String> tokens, int indice) {
    for (Frase frase : frasesPorPrimera.getOrDefault(tokens.get(indice), List.of())) {
      if (indice + frase.tokens.length > tokens.size()) {
        continue;
      }
      boolean coincide = true;
      for (int j = 0; j < frase.tokens.length; j++) {
        if (!tokens.get(indice + j).equals(frase.tokens[j])) {
          coincide = false;
          break;
        }
      }
      if (coincide) {
        return frase;
      }
    }
    return null;
  }

  private String lematizar(String idioma, String token) {
    Map<String, String> lemas = switch (idioma) {
      case "en" -> lemasEn;
      case "pt" -> lemasPt;
      case "es" -> lemasEs;
      default -> Map.of();
    };
    return lemas.getOrDefault(token, token);
  }

  private static void cargarLemas(Map<String, String> destino, String recurso)
      throws IOException {
    InputStream entrada = Normalizador.class.getResourceAsStream(recurso);
    if (entrada == null) {
      throw new IOException("no se encontró el recurso " + recurso);
    }
    try (BufferedReader lector =
             new BufferedReader(new InputStreamReader(entrada, StandardCharsets.UTF_8))) {
      String linea;
      while ((linea = lector.readLine()) != null) {
        int separador = linea.indexOf('\t');
        if (separador > 0 && separador < linea.length() - 1) {
          destino.put(linea.substring(0, separador), linea.substring(separador + 1));
        }
      }
    }
  }

  private Set<String> stopwordsDe(String idioma) {
    return switch (idioma) {
      case "en" -> stopwordsEn;
      case "pt" -> stopwordsPt;
      case "es" -> stopwordsEs;
      default -> Set.of();
    };
  }

  private String stem(String idioma, String token) {
    switch (idioma) {
      case "en":
        return stemIngles(token);
      case "pt":
        stemmerPt.setCurrent(token);
        stemmerPt.stem();
        return stemmerPt.getCurrent();
      case "es":
        stemmerEs.setCurrent(prepararStemEspanol(token));
        stemmerEs.stem();
        return stemmerEs.getCurrent();
      default:
        return token;
    }
  }

  /**
   * NLTK elimina una de las consonantes dobles cuando el stem inglés tiene
   * tres letras y la palabra original terminaba en "ed" o "ing" (added -> ad,
   * egged -> eg). El stemmer de Lucene conserva la consonante doble.
   */
  private String stemIngles(String token) {
    stemmerEn.setCurrent(token);
    stemmerEn.stem();
    String stem = stemmerEn.getCurrent();
    if ((token.endsWith("ed") || token.endsWith("ing"))
        && stem.length() == 3
        && stem.charAt(1) == stem.charAt(2)
        && "aeiou".indexOf(stem.charAt(2)) < 0) {
      return stem.substring(0, 2);
    }
    return stem;
  }

  /**
   * El stemmer Spanish de Lucene solo reconoce los sufijos acentuados
   * "ación" y "ución", mientras que NLTK también elimina "acion" y "ucion".
   * Se acentúa el sufijo antes de stemizar para obtener el mismo resultado.
   */
  private static String prepararStemEspanol(String token) {
    if (token.endsWith("acion")) {
      return token.substring(0, token.length() - 5) + "ación";
    }
    if (token.endsWith("ucion")) {
      return token.substring(0, token.length() - 5) + "ución";
    }
    return token;
  }

  private String detectarIdioma(String texto) {
    List<String> tokens = tokenizar(quitarAcentos(texto.toLowerCase(Locale.ROOT)));
    int es = 0;
    int en = 0;
    int pt = 0;
    int limite = Math.min(4000, tokens.size());
    for (int i = 0; i < limite; i++) {
      String token = tokens.get(i);
      if (distintivasEs.contains(token)) {
        es++;
      } else if (distintivasEn.contains(token)) {
        en++;
      } else if (distintivasPt.contains(token)) {
        pt++;
      }
    }
    if (es == 0 && en == 0 && pt == 0) {
      return "es";
    }
    if (es >= en && es >= pt) {
      return "es";
    }
    return en >= pt ? "en" : "pt";
  }

  private String limpiarBoilerplate(String texto) {
    texto = URL.matcher(texto).replaceAll(" ");
    texto = WWW.matcher(texto).replaceAll(" ");
    texto = TIMESTAMP.matcher(texto).replaceAll(" ");
    texto = CAPTURES.matcher(texto).replaceAll(" ");
    texto = ARCHIVE.matcher(texto).replaceAll(" ");
    return PALABRAS_URL.matcher(texto).replaceAll(" ");
  }

  private String colapsarSiglas(String texto) {
    texto = SIGLAS_ESPACIADAS.matcher(texto).replaceAll("");
    return reemplazar(SIGLAS, texto, m -> m.group().replace(".", ""));
  }

  private String normalizarFechas(String texto, String idioma) {
    texto = reemplazar(FECHA, texto, this::normalizarFecha);
    texto = reemplazar(FECHA_ISO, texto, this::normalizarFechaISO);
    texto = reemplazar(FECHA_NUMERICA, texto, m -> normalizarFechaNumerica(m, idioma));
    texto = reemplazar(FECHA_COMPACTA, texto, this::normalizarFechaCompacta);
    return RANGO_ANIOS.matcher(texto).replaceAll("$1-$2");
  }

  private String normalizarFecha(Matcher m) {
    try {
      String diaTexto = m.group("dia") != null ? m.group("dia") : m.group("dia2");
      String mesTexto = m.group("mes") != null ? m.group("mes") : m.group("mes2");
      String anioTexto = m.group("anio") != null ? m.group("anio") : m.group("anio2");
      int dia = Integer.parseInt(diaTexto);
      int mes = MESES.get(mesTexto);
      int anio = Integer.parseInt(anioTexto);
      if (!fechaValida(anio, mes, dia)) {
        return m.group();
      }
      return fecha(anio, mes, dia);
    } catch (NumberFormatException e) {
      return m.group();
    }
  }

  private String normalizarFechaISO(Matcher m) {
    try {
      int anio = Integer.parseInt(m.group("anio"));
      int mes = Integer.parseInt(m.group("mes"));
      int dia = Integer.parseInt(m.group("dia"));
      if (!fechaValida(anio, mes, dia)) {
        return m.group();
      }
      return fecha(anio, mes, dia);
    } catch (NumberFormatException e) {
      return m.group();
    }
  }

  private String normalizarFechaNumerica(Matcher m, String idioma) {
    try {
      int a = Integer.parseInt(m.group("a"));
      int b = Integer.parseInt(m.group("b"));
      int c = Integer.parseInt(m.group("c"));
      if (a > 31 || b > 31) {
        return m.group();
      }

      int anio = c;
      if (c < 100) {
        anio = c <= 29 ? 2000 + c : 1900 + c;
      }

      int dia;
      int mes;
      if (a > 12) {
        dia = a;
        mes = b;
      } else if (b > 12) {
        dia = b;
        mes = a;
      } else if ("en".equals(idioma)) {
        mes = a;
        dia = b;
      } else {
        dia = a;
        mes = b;
      }

      if (!fechaValida(anio, mes, dia)) {
        return m.group();
      }
      return fecha(anio, mes, dia);
    } catch (NumberFormatException e) {
      return m.group();
    }
  }

  private String normalizarFechaCompacta(Matcher m) {
    try {
      int anio = Integer.parseInt(m.group(1));
      int mes = Integer.parseInt(m.group(2));
      int dia = Integer.parseInt(m.group(3));
      if (!fechaValida(anio, mes, dia)) {
        return m.group();
      }
      return fecha(anio, mes, dia);
    } catch (NumberFormatException e) {
      return m.group();
    }
  }

  private static boolean fechaValida(int anio, int mes, int dia) {
    if (anio < 1) {
      return false;
    }
    try {
      LocalDate.of(anio, mes, dia);
      return true;
    } catch (DateTimeException e) {
      return false;
    }
  }

  private static String fecha(int anio, int mes, int dia) {
    return String.format(Locale.ROOT, "%04d-%02d-%02d", anio, mes, dia);
  }

  private String normalizarNumeros(String texto) {
    if ("conservar".equals(cfg.numeros())) {
      return texto;
    }
    texto = NUMERO_AGRUPADO.matcher(texto).replaceAll("<num>");
    return reemplazar(NUMERO, texto, m -> {
      String token = m.group();
      if (token.length() == 4) {
        try {
          int valor = Integer.parseInt(token);
          if (valor >= cfg.anioMin() && valor <= cfg.anioMax()) {
            return token;
          }
        } catch (NumberFormatException e) {
          return "<num>";
        }
      }
      return "<num>";
    });
  }

  private void cargarThesaurus() throws IOException {
    Path ruta = cfg.rutaThesaurus();
    if (ruta == null || !Files.exists(ruta)) {
      return;
    }
    for (String linea : Files.readAllLines(ruta, StandardCharsets.UTF_8)) {
      linea = linea.strip();
      if (linea.isEmpty() || linea.startsWith("#") || !linea.contains(":")) {
        continue;
      }
      int separador = linea.indexOf(':');
      List<String> tokens = tokenizar(quitarAcentos(
          linea.substring(0, separador).toLowerCase(Locale.ROOT)));
      String canonico = canonico(linea.substring(separador + 1));
      if (tokens.isEmpty() || canonico.isEmpty()) {
        continue;
      }
      if (tokens.size() == 1) {
        if (stopwordsEs.contains(tokens.get(0))) {
          continue;
        }
        thesaurus.put(tokens.get(0), canonico);
      } else {
        String[] arreglo = tokens.toArray(String[]::new);
        frasesPorPrimera.computeIfAbsent(arreglo[0], clave -> new ArrayList<>())
            .add(new Frase(arreglo, canonico));
      }
    }
    for (List<Frase> frases : frasesPorPrimera.values()) {
      frases.sort((a, b) -> Integer.compare(b.tokens.length, a.tokens.length));
    }
  }

  private static String canonico(String texto) {
    List<String> tokens = tokenizar(quitarAcentos(texto.toLowerCase(Locale.ROOT)));
    List<String> partes = new ArrayList<>();
    for (String token : tokens) {
      if (!CONECTORES.contains(token)) {
        partes.add(token);
      }
    }
    return String.join("_", partes);
  }

  private static List<String> tokenizar(String texto) {
    List<String> tokens = new ArrayList<>();
    Matcher m = TOKEN.matcher(texto);
    while (m.find()) {
      tokens.add(m.group());
    }
    return tokens;
  }

  private static String quitarAcentos(String texto) {
    return MARCAS.matcher(Normalizer.normalize(texto, Normalizer.Form.NFD)).replaceAll("");
  }

  private static String reemplazar(Pattern patron, String texto,
                                   Function<Matcher, String> reemplazo) {
    Matcher m = patron.matcher(texto);
    StringBuilder resultado = new StringBuilder();
    while (m.find()) {
      m.appendReplacement(resultado, Matcher.quoteReplacement(reemplazo.apply(m)));
    }
    m.appendTail(resultado);
    return resultado.toString();
  }

  private static Set<String> cargarStopwords(String recurso) throws IOException {
    InputStream entrada = Normalizador.class.getResourceAsStream(recurso);
    if (entrada == null) {
      throw new IOException("no se encontró el recurso " + recurso);
    }
    Set<String> stopwords = new HashSet<>();
    try (BufferedReader lector =
             new BufferedReader(new InputStreamReader(entrada, StandardCharsets.UTF_8))) {
      String linea;
      while ((linea = lector.readLine()) != null) {
        linea = linea.strip();
        if (!linea.isEmpty()) {
          stopwords.add(linea);
        }
      }
    }
    return stopwords;
  }

  private static String leerTexto(Path archivo) throws IOException {
    CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.IGNORE)
        .onUnmappableCharacter(CodingErrorAction.IGNORE);
    return decoder.decode(ByteBuffer.wrap(Files.readAllBytes(archivo))).toString();
  }

  private static Cabecera leerCabecera(String texto) {
    String url = "";
    String titulo = "";
    String fecha = "";
    Set<String> claves = Set.of("url", "titulo", "fecha");
    int posicion = 0;
    int lineas = 0;

    while (lineas < 10) {
      int fin = texto.indexOf('\n', posicion);
      String linea = (fin < 0 ? texto.substring(posicion) : texto.substring(posicion, fin))
          .stripTrailing();
      if (linea.strip().isEmpty()) {
        posicion = fin < 0 ? texto.length() : fin + 1;
        break;
      }
      int separador = linea.indexOf(':');
      if (separador < 0) {
        break;
      }
      String clave = quitarAcentos(linea.substring(0, separador).strip()
          .toLowerCase(Locale.ROOT));
      if (!claves.contains(clave)) {
        break;
      }
      String valor = linea.substring(separador + 1).strip();
      switch (clave) {
        case "url" -> url = valor;
        case "titulo" -> titulo = valor;
        case "fecha" -> fecha = valor;
        default -> {
        }
      }
      lineas++;
      if (fin < 0) {
        posicion = texto.length();
        break;
      }
      posicion = fin + 1;
    }
    return new Cabecera(url, titulo, fecha, texto.substring(posicion));
  }

  private static Map<String, Integer> crearMeses() {
    Map<String, Integer> meses = new HashMap<>();
    meses.put("enero", 1);
    meses.put("febrero", 2);
    meses.put("marzo", 3);
    meses.put("abril", 4);
    meses.put("mayo", 5);
    meses.put("junio", 6);
    meses.put("julio", 7);
    meses.put("agosto", 8);
    meses.put("septiembre", 9);
    meses.put("setiembre", 9);
    meses.put("octubre", 10);
    meses.put("noviembre", 11);
    meses.put("diciembre", 12);
    meses.put("january", 1);
    meses.put("february", 2);
    meses.put("march", 3);
    meses.put("april", 4);
    meses.put("may", 5);
    meses.put("june", 6);
    meses.put("july", 7);
    meses.put("august", 8);
    meses.put("september", 9);
    meses.put("october", 10);
    meses.put("november", 11);
    meses.put("december", 12);
    meses.put("janeiro", 1);
    meses.put("fevereiro", 2);
    meses.put("marco", 3);
    meses.put("maio", 5);
    meses.put("junho", 6);
    meses.put("julho", 7);
    meses.put("setembro", 9);
    meses.put("outubro", 10);
    meses.put("novembro", 11);
    meses.put("dezembro", 12);
    meses.put("ene", 1);
    meses.put("feb", 2);
    meses.put("mar", 3);
    meses.put("abr", 4);
    meses.put("jun", 6);
    meses.put("jul", 7);
    meses.put("ago", 8);
    meses.put("sep", 9);
    meses.put("sept", 9);
    meses.put("oct", 10);
    meses.put("nov", 11);
    meses.put("dic", 12);
    meses.put("jan", 1);
    meses.put("apr", 4);
    meses.put("aug", 8);
    meses.put("dec", 12);
    return Map.copyOf(meses);
  }

  private static String crearPatronMeses() {
    List<String> nombres = new ArrayList<>(MESES.keySet());
    nombres.sort((a, b) -> Integer.compare(b.length(), a.length()));
    return String.join("|", nombres);
  }
}
