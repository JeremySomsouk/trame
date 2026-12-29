# Trame Android · Fusion et APK signé sur Mac

Branche `fix/android-tv-player-focus` vers `main`. Les changements concernent le lecteur Android sur téléphone et TV, avec VLC et le lecteur système.

La dernière version observée est `v0.9.4`. Les commandes proposent `v0.9.5` (code 905). Si une autre version est prévue, adapter la variable `tag`. Le script de release adapte le manifeste dans son répertoire temporaire. Aucune modification du manifeste source, aucun tag et aucune publication ne sont nécessaires pour construire l’APK.

## 1. Fusion locale

Depuis la racine du dépôt sur le Mac qui possède la clé habituelle, exécuter ce bloc si la branche est encore à fusionner. Il s’arrête si le dépôt contient des changements locaux ou si une avance rapide est impossible. En cas de divergence, examiner les commits avant de fusionner. Si la fusion a déjà été faite sur GitHub, utiliser simplement `git switch main` puis `git pull --ff-only origin main`.

```bash
(
  set -e
  test -z "$(git status --porcelain)" || { echo "Modifications locales à conserver avant de continuer"; exit 1; }
  git fetch origin --tags
  git switch main
  git merge --ff-only origin/main
  git log --oneline main..origin/fix/android-tv-player-focus
  git merge --ff-only origin/fix/android-tv-player-focus
  git log -1 --oneline
)
```

## 2. Construire et signer

Sur un Mac déjà configuré, le bloc ci-dessous suffit après la fusion. Le SDK utilisé doit contenir la plateforme 36, les build-tools 36.0.0 et le NDK 27.1.12297006 (ou définir `ANDROID_NDK_HOME`). Le dépôt utilise JDK 17+, Kotlin/JVM 2.2, Python 3 et Rust 1.88+. Pour un premier build, installer les cibles avec `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android`.

Le script privilégie les deux variables `ANDROID_KEYSTORE_BASE64` et `ANDROID_KEYSTORE_PASSWORD` si elles sont renseignées. Sinon il utilise `.android-signing/trame.p12` et `.android-signing/password`. Conserver la clé de la version déjà installée. Si elle manque, restaurer la sauvegarde et ne pas générer une nouvelle identité. Ne jamais ajouter ces fichiers à Git.

```bash
(
  set -e
  tag=v0.9.5
  if git rev-parse --verify --quiet "refs/tags/$tag" >/dev/null; then
    echo "$tag existe déjà, vérifier la version avant de construire"
    exit 1
  fi
  export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
  if [ ! -d "$ANDROID_HOME" ]; then
    export ANDROID_HOME="$(brew --prefix)/share/android-commandlinetools"
  fi
  tools="$ANDROID_HOME/build-tools/36.0.0"
  test -x "$tools/apksigner" || { echo "Vérifier ANDROID_HOME et les build-tools"; exit 1; }
  ./scripts/build-android.sh --release "$tag"
  apk="dist/Trame-$tag-Android.apk"
  "$tools/apksigner" verify --print-certs "$apk"
  "$tools/aapt2" dump badging "$apk" | head -n 1
  shasum -a 256 "$apk"
)
```

Le script produit `dist/Trame-v0.9.5-Android.apk` et sa copie `dist/Trame.apk`. Vérifier le paquet `app.trame.player`, le code 905 et le nom 0.9.5. Comparer l’empreinte SHA-256 du certificat à celle d’un APK officiel précédent avec le même `apksigner verify --print-certs`. Le SHA-256 du fichier complet change à chaque version.

## 3. Essai sur les appareils

Lancer `./scripts/test.sh` pour la suite complète, avec Swift 6 sur Mac. Pour installer en conservant les données, utiliser `adb devices` puis `adb -s SERIAL install -r dist/Trame-v0.9.5-Android.apk` en remplaçant `SERIAL`. Si Android refuse la signature, vérifier la clé avant toute désinstallation.

| Essai | Résultat attendu |
| --- | --- |
| Box, commandes visibles, sélection perdue | ↓ redonne accès au lecteur sans attendre la disparition des commandes. |
| Box, depuis Lecture/Pause | ↑ sélectionne la progression, ↓ les options audio. Les flèches horizontales naviguent entre les boutons. |
| Box, commandes masquées | ← / → saute de 10 s et sélectionne la progression. Maintenir accélère à 1 min après 1,5 s. |
| Téléphone, tap simple puis double tap au centre | Afficher ou masquer les commandes, puis alterner entre lecture et pause. |
| Deux, trois puis quatre taps sur le même tiers latéral | Sauts cumulés de 10, 20 puis 30 s, avec compteur animé. Tester les deux sens et les bornes. |
| Appui long pendant la lecture à 1,5× | Passage à 2×, puis retour à 1,5× au relâchement, à l’annulation ou en quittant l’application. |
| Glissement horizontal sur l’image | Aperçu du temps cible, déplacement au relâchement. Une largeur représente au maximum deux minutes. |
| Glissement vertical et pincement | Luminosité à gauche, volume à droite, jauges latérales. Un deuxième doigt annule le geste simple et permet le zoom. |
| Direct sans retour arrière et écran verrouillé | Aucun saut sur un flux non navigable. Une fois verrouillé, un tap révèle le déverrouillage. |

Répéter sur les deux moteurs. Après validation de la fusion locale, exécuter `git push origin main` si nécessaire. Pour un simple APK signé, s’arrêter ici. Le script `scripts/publish-release.sh` construit aussi macOS, pousse un tag et publie sur GitHub.
