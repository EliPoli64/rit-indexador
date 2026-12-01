import argparse
import heapq
import json
import math
import os
import re
import shutil
import sys
import time
from collections import defaultdict
from datetime import datetime

import normalizar as norm


# varints y texto

def wv(archivo, numero):
    # entero base-128, 1 byte si < 128, 2 si < 16384, etc.
    while True:
        byte = numero & 0x7f
        numero >>= 7
        if numero:
            archivo.write(bytes([byte | 0x80]))
        else:
            archivo.write(bytes([byte]))
            return


def rv(archivo):
    desplazamiento = 0
    resultado = 0
    while True:
        byte = archivo.read(1)
        if not byte:
            return None
        resultado |= (byte[0] & 0x7f) << desplazamiento # 0111 1111
        if not (byte[0] & 0x80):
            return resultado
        desplazamiento += 7


def escribirTexto(archivo, texto):
    datos = texto.encode('utf-8')
    wv(archivo, len(datos))
    archivo.write(datos)


def leerTexto(archivo):
    largo = rv(archivo)
    if largo is None:
        return ''
    return archivo.read(largo).decode('utf-8', errors='replace')


# spimi

def escribirBloque(ruta, postings):
    # vuelca el dict en RAM como bloque ordenado por termino
    with open(ruta, 'wb') as archivo:
        for termino in sorted(postings):
            escribirTexto(archivo, termino)
            lista = postings[termino]
            wv(archivo, len(lista))
            for docId, tf in lista:
                wv(archivo, docId)
                wv(archivo, tf)


def leerBloque(archivo):
    # generador de (termino, [(docId, tf), ...]) en orden
    while True:
        termino = leerTexto(archivo)
        if termino == '':
            return
        n = rv(archivo)
        lista = [(rv(archivo), rv(archivo)) for _ in range(n)]
        yield termino, lista


def mezclarBloques(bloques, rutaPostings, rutaLexico):
    # fusiona los bloques ordenados en el indice final con delta encoding
    archivos = [open(b, 'rb') for b in bloques]
    generadores = [leerBloque(a) for a in archivos]

    # heap por (termino, indiceBloque, lista), el indice conserva el orden
    # de docId dentro de cada termino al concatenar
    heap = []
    for i, generador in enumerate(generadores):
        try:
            termino, lista = next(generador)
            heap.append((termino, i, lista))
        except StopIteration:
            pass
    heapq.heapify(heap)

    totalPostings = 0
    with open(rutaPostings, 'wb') as fp, open(rutaLexico, 'wb') as fl:
        while heap:
            termino = heap[0][0]
            listaTotal = []
            while heap and heap[0][0] == termino:
                _, i, lista = heapq.heappop(heap)
                listaTotal.extend(lista)
                try:
                    siguiente, siguienteLista = next(generadores[i])
                    heapq.heappush(heap, (siguiente, i, siguienteLista))
                except StopIteration:
                    pass

            escribirTexto(fl, termino)
            wv(fl, len(listaTotal))
            wv(fl, fp.tell())

            anterior = 0
            for docId, tf in listaTotal:
                wv(fp, docId - anterior)  # delta: ahorra bytes
                wv(fp, tf)
                anterior = docId
            totalPostings += len(listaTotal)

    for archivo in archivos:
        archivo.close()
    return totalPostings


# construccion

def construirIndice(rutaColeccion, rutaIndice, opciones, bloqueDocs=10000, limite=0):
    inicio = time.time()
    os.makedirs(rutaIndice, exist_ok=True)
    temporal = os.path.join(rutaIndice, '_tmp')
    if os.path.isdir(temporal):
        shutil.rmtree(temporal)
    os.makedirs(temporal)

    archivos = []
    for root, dirs, files in os.walk(rutaColeccion):
        dirs.sort()
        for nombre in sorted(files):
            if nombre.endswith('.txt'):
                archivos.append(os.path.join(root, nombre))
    archivos.sort()
    if limite:
        archivos = archivos[:limite]

    postings = defaultdict(list)
    bloques = []
    docs = []
    tokensTotales = 0
    saltados = 0
    idiomas = defaultdict(int)

    for ruta in archivos:
        try:
            tokens, idioma, meta = norm.normalizarDocumentoConMetadatos(ruta, opciones)
        except Exception as error:
            saltados += 1
            print(f'aviso: saltado {ruta}: {error}', file=sys.stderr)
            continue

        docId = len(docs)
        tf = defaultdict(int)
        for token in tokens:
            tf[token] += 1
        for token, frecuencia in tf.items():
            postings[token].append((docId, frecuencia))

        relativa = os.path.relpath(ruta, rutaColeccion)
        docs.append((
            meta.get('url') or relativa,
            meta.get('titulo', ''),
            meta.get('fecha', ''),
            len(tokens),
            idioma,
            relativa,
        ))
        tokensTotales += len(tokens)
        idiomas[idioma] += 1

        # volcar a disco cada bloqueDocs para no llenar la ram
        if len(docs) % bloqueDocs == 0:
            bloques.append(os.path.join(temporal, f'bloque_{len(bloques):05d}.bin'))
            escribirBloque(bloques[-1], postings)
            postings = defaultdict(list)

        if len(docs) % 100 == 0:
            print(f'{len(docs)} docs, {tokensTotales} tokens', file=sys.stderr)

    if postings:
        bloques.append(os.path.join(temporal, f'bloque_{len(bloques):05d}.bin'))
        escribirBloque(bloques[-1], postings)

    rutaPostings = os.path.join(rutaIndice, 'postings.bin')
    rutaLexico = os.path.join(rutaIndice, 'lexico.bin')
    if bloques:
        totalPostings = mezclarBloques(bloques, rutaPostings, rutaLexico)
    else:
        open(rutaPostings, 'wb').close()
        open(rutaLexico, 'wb').close()
        totalPostings = 0

    with open(os.path.join(rutaIndice, 'docs.bin'), 'wb') as archivo:
        archivo.write(b'APATA3\x00\x00')
        wv(archivo, len(docs))
        for url, titulo, fecha, largo, idioma, relativa in docs:
            escribirTexto(archivo, url)
            escribirTexto(archivo, titulo)
            escribirTexto(archivo, fecha)
            wv(archivo, largo)
            archivo.write(bytes([('es', 'en', 'pt', 'otro').index(idioma)]))
            escribirTexto(archivo, relativa)

    shutil.rmtree(temporal, ignore_errors=True)

    duracion = time.time() - inicio
    stats = {
        'formato': 3,
        'fechaIndexado': datetime.now().isoformat(timespec='seconds'),
        'N': len(docs),
        'tokens': tokensTotales,
        'vocabulario': len(postings) if not bloques else _contarTerminos(rutaLexico),
        'postings': totalPostings,
        'avgdl': (tokensTotales / len(docs)) if docs else 0,
        'saltados': saltados,
        'idiomas': dict(idiomas),
        'tiempo': duracion,
        'bloques': len(bloques),
        'opciones': opciones,
    }
    with open(os.path.join(rutaIndice, 'stats.json'), 'w', encoding='utf-8') as archivo:
        json.dump(stats, archivo, ensure_ascii=False, indent=2)

    print(f'indexado: {len(docs)} docs, {tokensTotales} tokens, '
          f'{stats["vocabulario"]} terminos, {totalPostings} postings, '
          f'{duracion:.1f}s, saltados={saltados}')
    return stats


def _contarTerminos(rutaLexico):
    total = 0
    with open(rutaLexico, 'rb') as archivo:
        while leerTexto(archivo) != '':
            rv(archivo)  # df
            rv(archivo)  # offset
            total += 1
    return total


# lectura y busqueda

def cargarIndice(rutaIndice):
    lexico = {}
    with open(os.path.join(rutaIndice, 'lexico.bin'), 'rb') as archivo:
        while True:
            termino = leerTexto(archivo)
            if termino == '':
                break
            df = rv(archivo)
            offset = rv(archivo)
            lexico[termino] = (df, offset)

    docs = []
    with open(os.path.join(rutaIndice, 'docs.bin'), 'rb') as archivo:
        if archivo.read(8) != b'APATA3\x00\x00':
            raise ValueError('indice viejo o corrupto: volver a ejecutar "indexar"')
        cantidad = rv(archivo)
        for _ in range(cantidad):
            url = leerTexto(archivo)
            titulo = leerTexto(archivo)
            fecha = leerTexto(archivo)
            largo = rv(archivo)
            codigo = archivo.read(1)[0]
            relativa = leerTexto(archivo)
            docs.append((url, titulo, fecha, largo, ('es', 'en', 'pt', 'otro')[codigo], relativa))

    with open(os.path.join(rutaIndice, 'stats.json'), encoding='utf-8') as archivo:
        stats = json.load(archivo)
    return lexico, docs, stats


def buscar(rutaIndice, consulta, opciones, topk=10):
    lexico, docs, stats = cargarIndice(rutaIndice)
    N = stats['N']
    puntajes = defaultdict(float)

    with open(os.path.join(rutaIndice, 'postings.bin'), 'rb') as postings:
        for grupo in re.split(r'\s+OR\s+', consulta, flags=re.IGNORECASE):
            terminos = norm.normalizarTexto(grupo, opciones)
            terminos = [t for t in terminos if t]
            if not terminos:
                continue

            listas = []
            for termino in terminos:
                if termino not in lexico:
                    listas = []
                    break
                df, offset = lexico[termino]
                postings.seek(offset)
                lista = {}
                anterior = 0
                for _ in range(df):
                    anterior += rv(postings)  # delta
                    tf = rv(postings)
                    lista[anterior] = tf
                listas.append((df, lista))

            if not listas:
                continue

            comunes = dict(listas[0][1])
            for _, lista in listas[1:]:
                comunes = {d: comunes[d] for d in comunes.keys() & lista.keys()}
            if not comunes:
                continue

            for df, lista in listas:
                idf = math.log((N + 1) / (df + 1)) + 1.0
                for docId in comunes:
                    puntajes[docId] += (1.0 + math.log(lista[docId])) * idf

    resultados = []
    for docId, puntaje in puntajes.items():
        largo = docs[docId][3] or 1
        resultados.append((docId, puntaje / math.sqrt(largo)))
    resultados.sort(key=lambda x: (-x[1], x[0]))
    return [(docId, puntaje, docs[docId]) for docId, puntaje in resultados[:topk]]


def main():
    parser = argparse.ArgumentParser(description='Indexador propio TF/IDF')
    parser.add_argument('comando', choices=['indexar', 'buscar'])
    parser.add_argument('consulta', nargs='?')
    parser.add_argument('--config')
    parser.add_argument('--coleccion')
    parser.add_argument('--indice')
    parser.add_argument('--limite', type=int, default=0)
    parser.add_argument('--topk', type=int, default=10)
    args = parser.parse_args()

    config = norm.cargarConfiguracionCompleta(args.config)

    def ruta(valor):
        return valor if os.path.isabs(valor) else os.path.join(norm.RUTA_RAIZ, valor)

    rutaIndice = ruta(args.indice or config['indexador']['rutaIndice'])

    if args.comando == 'indexar':
        norm.cargarThesaurus(ruta(config['thesaurus']['ruta']))
        coleccion = ruta(args.coleccion or config['coleccion']['rutaColeccion'])
        construirIndice(coleccion, rutaIndice, config['normalizacion'],
                        config['indexador']['bloqueDocs'], args.limite)
        return

    if not args.consulta:
        parser.error('falta la consulta')
    norm.cargarThesaurus(ruta(config['thesaurus']['ruta']))
    for docId, puntaje, (url, titulo, fecha, largo, idioma, relativa) in buscar(
            rutaIndice, args.consulta, config['normalizacion'], args.topk):
        print(f'{puntaje:.4f}\t{docId}\t{idioma}\t{fecha or "-"}\t{url}\t{titulo}')


if __name__ == '__main__':
    main()
