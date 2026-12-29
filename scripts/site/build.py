"""Generate the six static pages served from download/ with Python 3."""
import csv
import html
import sys
from pathlib import Path
from string import Template

SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[1]
OUT = ROOT / "download"
HOST = "https://trametv.pages.dev"
LANGS = dict(en="English", fr="Français", es="Español", it="Italiano", de="Deutsch", nl="Nederlands")


def build():
    with (ROOT / "Shared/Resources/interface.tsv").open(encoding="utf-8") as file:
        rows = csv.reader(file, delimiter="\t")
        languages = next(rows)
        app = {row[0]: dict(zip(languages, row)) for row in rows if row}
    if set(languages) != LANGS.keys():
        raise ValueError("Update website languages to match the app")
    template = Template((SOURCE / "page.html").read_text(encoding="utf-8"))
    paths = {code: "/" if code == "en" else f"/{code}/" for code in LANGS}
    alternatives = "\n  ".join(
        f'<link rel="alternate" hreflang="{code}" href="{HOST}{path}">'
        for code, path in {**paths, "x-default": "/"}.items()
    )
    translations = {code: {} for code in LANGS}
    for line in (SOURCE / "copy.tsv").read_text(encoding="utf-8").splitlines():
        key, *values = line.split("\t")
        if key == "key":
            assert values == list(LANGS)
            continue
        if len(values) != len(LANGS) or not all(values) or key in translations["en"]:
            raise ValueError(f"Check copy for {key}")
        for code, text in zip(LANGS, values):
            translations[code][key] = html.escape(text)
    for code, path in paths.items():
        links = []
        for lang, name in LANGS.items():
            current = ' aria-current="page"' if lang == code else ""
            links.append(f'<a lang="{lang}" hreflang="{lang}" href="{paths[lang]}"{current}>{name}</a>')
        setup = " → ".join(html.escape(app[key][code]) for key in ("Paramètres", "Configurer depuis un téléphone"))
        yield OUT / path.strip("/") / "index.html", template.substitute(
            lang=code, language=LANGS[code], path=path, canonical=HOST+path,
            alternates=alternatives, links="".join(links), setup=setup, **translations[code])
    urls = "".join(f"  <url><loc>{HOST}{p}</loc></url>\n" for p in paths.values())
    yield OUT / "sitemap.xml", ('<?xml version="1.0" encoding="UTF-8"?>\n'
                                '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
                                + urls + '</urlset>\n')


if __name__ == "__main__":
    for dest, content in build():
        if "--check" in sys.argv:
            if not dest.exists() or dest.read_text(encoding="utf-8") != content:
                sys.exit(f"Regenerate {dest} with python3 scripts/site/build.py")
        else:
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(content, encoding="utf-8")
