# Proyecto RIT parte 2: Indexador de colección

**Tema:** Intervención de Estados Unidos en América Latina  
**Autores:** Elías Ramírez Hernández, Ignacio Ramírez Sandí.  
**Curso:** Recuperación de la Información Textual.

## ¿Qué hay acá?

Indexar la colección completa, unos 257.321 archivos `.txt` y 17 GB, con dos indexadores: el de a pata en Python (`impPropia/`) y el de Lucene en Java (`impLucene/`). Los dos aplican las mismas políticas de normalización. La colección no se toca; la normalización y el índice se construyen aparte.

La estructura quedó más o menos así:

```
config/                 configuraciones de normalización
impLucene/              indexador y buscador en Java
impPropia/              normalizador, indexador y buscador en Python
recursos/               diccionarios de lemas para lematización
output/                 índices del indexador propio
indice2/                índice de Lucene
```

Los comandos de abajo suponen que estás en la raíz del repo. Si estás dentro de `impLucene/`, agregá `../` a las rutas de config, colección e índice.

## Indexador de a pata

### Indexar

```bash
.venv/bin/python impPropia/indexadorAPata.py indexar \
  --config config/indexer.conf \
  --coleccion "$HOME/Documents/new-collection/HTMLs"
```

`indexar` acepta:

- `--config RUTA`: configuración a usar. Por defecto `config/indexer.conf`.
- `--coleccion RUTA`: carpeta con los documentos. Por defecto `coleccion`.
- `--indice RUTA`: carpeta del índice. Por defecto la que dice la config.
- `--limite N`: indexa solo los primeros N documentos, para probar.

### Buscar

```bash
.venv/bin/python impPropia/indexadorAPata.py buscar "golpe de estado" \
  --config config/indexer.conf \
  --indice output/indexAPata \
  --topk 10
```

`buscar` acepta `--config`, `--indice` y `--topk`. La consulta se normaliza con la misma config del índice. Si cambiás la config, cambian los términos y la búsqueda deja de coincidir.

## Indexador de Lucene

### Compilar

Hace falta un JDK 21. El repo trae el wrapper de Maven:

```bash
cd impLucene
./mvnw clean package
cd ..
```

### Indexar

```bash
java -jar impLucene/target/indexador-1.0.jar \
  -config config/indexer.conf \
  -docs "$HOME/Documents/new-collection/HTMLs" \
  -index indice2
```

Opciones:

- `-config RUTA`: configuración de normalización. Por defecto `config/indexer.conf`.
- `-docs RUTA`: documentos a indexar. Por defecto `HTMLs2`.
- `-index RUTA`: carpeta del índice. Por defecto `indice2`.
- `-thesaurus RUTA`: reemplaza el tesauro de la config.
- `-update`: actualiza un índice existente. Sin esto, crea uno nuevo.
- `-create`: fuerza la creación.
- `-h`: muestra la ayuda.

Lucene guarda el índice en una carpeta, no en un solo archivo.

### Buscar

```bash
java -cp "impLucene/target/indexador-1.0.jar:impLucene/target/lib/*" Buscador \
  -config config/indexer.conf \
  -index indice2 \
  -topk 10 \
  golpe de estado
```

`Buscador` acepta `-config`, `-index`, `-thesaurus` y `-topk`. La consulta va al final. Los términos de un grupo se unen con AND y los grupos separados por `OR` se unen con OR. Usa BM25.

## Configuraciones

Hay una config base y tres variantes para comparar políticas:

```
config/indexer.conf                 stemming + tesauro          -> output/indexAPata
config/indexer-lematizado.conf      lematización                -> output/indexAPata-lematizado
config/indexer-sin-stemming.conf    sin stemming ni lematización -> output/indexAPata-sin-stemming
config/indexer-sin-tesauro.conf     stemming sin tesauro        -> output/indexAPata-sin-tesauro
```

Cada variante escribe su índice en una carpeta distinta. Para construir las variantes de APata:

```bash
.venv/bin/python impPropia/indexadorAPata.py indexar \
  --config config/indexer-lematizado.conf \
  --coleccion "$HOME/Documents/new-collection/HTMLs"
```

Cambiá `indexer-lematizado.conf` por `indexer-sin-stemming.conf` o `indexer-sin-tesauro.conf` para las otras dos. Para Lucene es igual, pero pasando `-config` y `-index` con otro nombre:

```bash
java -jar impLucene/target/indexador-1.0.jar \
  -config config/indexer-lematizado.conf \
  -docs "$HOME/Documents/new-collection/HTMLs" \
  -index output/indexLucene-lematizado
```

La lematización usa los archivos `recursos/lemas-es.tsv`, `lemas-en.tsv` y `lemas-pt.tsv`. Si hay que regenerarlos, `impPropia/generarLemas.py` los reconstruye con simplemma.

## Notas

El tesauro por defecto es `thesaurus.txt`. También está `thesaurus-v2.txt` por si quieren probar otra política.

Los índices y `output/` están ignorados por Git para no saturar el repo.

La config base de APata tarda como 3 horas con la colección completa. Lucene tarda cerca de 1 hora 54 minutos. Las variantes usan la misma colección, así que conviene correrlas de a pocas para no saturar el disco.
