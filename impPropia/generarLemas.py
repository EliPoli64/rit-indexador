import os
import unicodedata

from simplemma.strategies.dictionaries import DEFAULT_DICTIONARY_FACTORY

RUTA_RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUTA_RECURSOS = os.path.join(RUTA_RAIZ, "recursos")


def quitarAcentos(texto: str) -> str:
    return ''.join(
        caracter for caracter in unicodedata.normalize('NFD', texto.lower())
        if unicodedata.category(caracter) != 'Mn'
    )


def generar(idioma: str) -> None:
    diccionario = DEFAULT_DICTIONARY_FACTORY.get_dictionary(idioma)
    candidatos = {}
    for forma, lema in diccionario.items():
        forma = quitarAcentos(forma.strip())
        lema = quitarAcentos(lema.strip())
        if not forma or not lema or not forma.isalnum() or not lema.isalnum():
            continue
        candidatos.setdefault(forma, set()).add(lema)

    # Si dos formas acentuadas colapsan en la misma forma sin tildes,
    # se elige el lema más corto y, en empate, el lexicográfico.
    resultado = {
        forma: sorted(lemas, key=lambda valor: (len(valor), valor))[0]
        for forma, lemas in candidatos.items()
    }

    ruta = os.path.join(RUTA_RECURSOS, f"lemas-{idioma}.tsv")
    with open(ruta, 'w', encoding='utf-8') as archivo:
        for forma in sorted(resultado):
            archivo.write(f"{forma}\t{resultado[forma]}\n")
    print(f"{idioma}: {len(resultado)} lemas -> {ruta}")


if __name__ == '__main__':
    os.makedirs(RUTA_RECURSOS, exist_ok=True)
    for codigo in ('es', 'en', 'pt'):
        generar(codigo)
