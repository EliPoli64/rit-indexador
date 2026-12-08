import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Opciones de normalización leídas de un archivo INI, con los mismos nombres
 * y valores por defecto que impPropia/normalizar.py.
 */
public record Configuracion(
    boolean stopwords,
    boolean stemming,
    boolean lematizacion,
    boolean thesaurus,
    boolean fechas,
    String numeros,
    int anioMin,
    int anioMax,
    String idioma,
    int longitudMinima,
    boolean limpiezaBoilerplate,
    Path rutaThesaurus) {

  public static Configuracion cargar(Path rutaConfig, Path thesaurusOverride) throws IOException {
    Map<String, Map<String, String>> ini = leerIni(rutaConfig);
    Map<String, String> norm = ini.getOrDefault("normalizacion", Map.of());
    Map<String, String> thes = ini.getOrDefault("thesaurus", Map.of());

    String rutaThesaurus = thesaurusOverride != null
        ? thesaurusOverride.toString()
        : thes.getOrDefault("ruta", "thesaurus.txt");

    return new Configuracion(
        booleano(norm, "stopwords", true),
        booleano(norm, "stemming", true),
        booleano(norm, "lematizacion", false),
        booleano(norm, "thesaurus", true),
        booleano(norm, "fechas", true),
        texto(norm, "numeros", "agrupar").equals("conservar") ? "conservar" : "agrupar",
        entero(norm, "aniomin", 1000),
        entero(norm, "aniomax", 2040),
        idioma(texto(norm, "idioma", "auto")),
        entero(norm, "longitudminima", 2),
        booleano(norm, "limpiezaboilerplate", true),
        Paths.get(rutaThesaurus));
  }

  private static Map<String, Map<String, String>> leerIni(Path ruta) throws IOException {
    Map<String, Map<String, String>> ini = new HashMap<>();
    if (ruta == null || !Files.exists(ruta)) {
      return ini;
    }
    String seccion = "";
    for (String cruda : Files.readAllLines(ruta, StandardCharsets.UTF_8)) {
      String linea = cruda.strip();
      if (linea.isEmpty() || linea.startsWith("#") || linea.startsWith(";")) {
        continue;
      }
      if (linea.startsWith("[") && linea.endsWith("]")) {
        seccion = linea.substring(1, linea.length() - 1).strip().toLowerCase(Locale.ROOT);
        ini.computeIfAbsent(seccion, clave -> new HashMap<>());
        continue;
      }
      int separador = linea.indexOf('=');
      if (separador < 0) {
        continue;
      }
      String clave = linea.substring(0, separador).strip().toLowerCase(Locale.ROOT);
      String valor = linea.substring(separador + 1).strip();
      ini.computeIfAbsent(seccion, s -> new HashMap<>()).put(clave, valor);
    }
    return ini;
  }

  private static String texto(Map<String, String> seccion, String clave, String defecto) {
    String valor = seccion.get(clave);
    return valor == null || valor.isEmpty() ? defecto : valor.toLowerCase(Locale.ROOT);
  }

  private static boolean booleano(Map<String, String> seccion, String clave, boolean defecto) {
    String valor = seccion.get(clave);
    if (valor == null) {
      return defecto;
    }
    return switch (valor.toLowerCase(Locale.ROOT)) {
      case "true", "1", "yes", "si", "sí", "on" -> true;
      case "false", "0", "no", "off" -> false;
      default -> defecto;
    };
  }

  private static int entero(Map<String, String> seccion, String clave, int defecto) {
    String valor = seccion.get(clave);
    if (valor == null) {
      return defecto;
    }
    try {
      return Integer.parseInt(valor);
    } catch (NumberFormatException e) {
      return defecto;
    }
  }

  private static String idioma(String valor) {
    return switch (valor) {
      case "es", "en", "pt", "otro" -> valor;
      default -> "auto";
    };
  }
}
