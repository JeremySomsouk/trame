# Trame Android · Fusion et APK signé sur Mac

Branche `fix/android-tv-player-focus` vers `main`. Les changements concernent le lecteur Android sur téléphone et TV, avec VLC et le lecteur système.

Une seule livraison en **v0.10.0** (code Android **1000**) depuis v0.9.4. La branche inclut les correctifs de focus, la nouvelle interface, les gestes et les panneaux du lecteur. Les versions Android, Rust et macOS sont alignées. Les nouveautés du lecteur concernent Android et Android TV. Le build local ne crée ni tag ni publication GitHub.

## 1. Fusion locale

Depuis la racine du dépôt sur le Mac qui possède la clé habituelle, exécuter ce bloc si la branche est encore à fusionner. Il s’arrête si le dépôt contient des changements locaux ou si une avance rapide est impossible. En cas de divergence, examiner les commits avant de fusionner. Si la fusion a déjà été faite sur GitHub, utiliser simplement `git switch main` puis `git pull --ff-only origin main`.

```bash
(
  set -e
  test -z "$(git status --porcelain)" || { echo "Modifications locales à conserver avant de continuer"; exit 1; }
  git fetch origin --tags
  git switch main
  git merge --ff-only origin/main
  git merge-base --is-ancestor HEAD origin/fix/android-tv-player-focus || { echo "Historique divergent, vérifier avant fusion"; exit 1; }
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
  tag=v0.10.0
  grep -q 'android:versionCode="1000" android:versionName="0.10.0"' Android/AndroidManifest.xml || { echo "Vérifier la branche et le manifeste"; exit 1; }
  if [ -z "${ANDROID_KEYSTORE_BASE64:-}" ] || [ -z "${ANDROID_KEYSTORE_PASSWORD:-}" ]; then
    test -s .android-signing/trame.p12 && test -s .android-signing/password || { echo "Clé locale ou mot de passe manquant"; exit 1; }
  fi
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

Le script produit `dist/Trame-v0.10.0-Android.apk` et sa copie `dist/Trame.apk`. Vérifier le paquet `app.trame.player`, le code 1000 et le nom 0.10.0. Comparer l’empreinte SHA-256 du certificat à celle d’un APK officiel précédent avec le même `apksigner verify --print-certs`. Le SHA-256 du fichier complet change à chaque version.

## 3. Essai sur les appareils

Lancer `./scripts/test.sh` pour la suite complète, avec Swift 6 sur Mac. Pour installer en conservant les données, utiliser `adb devices` puis `adb -s SERIAL install -r dist/Trame-v0.10.0-Android.apk` en remplaçant `SERIAL`. Si Android refuse la signature, vérifier la clé avant toute désinstallation.

| Essai | Résultat attendu |
| --- | --- |
| Box, commandes visibles, sélection perdue | ↓ redonne accès au lecteur sans attendre la disparition des commandes. |
| Box, depuis Lecture/Pause | ↑ sélectionne la progression, ↓ les options audio. Les flèches horizontales naviguent entre les boutons. |
| Box, commandes masquées sur un film ou une série | OK alterne lecture et pause. OK maintenu ouvre les options. ↓ affiche les commandes. ↑ ouvre les épisodes ou les options du film. |
| Box, direct avec plusieurs chaînes | OK affiche les informations. OK maintenu bascule le favori. ← / → change de chaîne, ↑ ouvre le guide et ↓ la liste des chaînes. Dans la liste, ← / → fait défiler les horaires. |
| Box, retour | Le premier retour masque les commandes ou demande confirmation. Un deuxième retour sous deux secondes ferme le lecteur. Testez aussi la désactivation de cette option. |
| Box, recherche temporelle sur un film | ← / → saute de 10 s et sélectionne la progression. Maintenir accélère à 1 min après 1,5 s. |
| Téléphone, tap simple puis double tap au centre | Afficher ou masquer les commandes, puis alterner entre lecture et pause. |
| Deux, trois puis quatre taps sur le même tiers latéral | Sauts cumulés de 10, 20 puis 30 s, avec compteur animé. Tester les deux sens et les bornes. |
| Appui long pendant la lecture à 1,5× | Passage à 2×, puis retour à 1,5× au relâchement, à l’annulation ou en quittant l’application. |
| Glissement horizontal sur l’image | Aperçu du temps cible, déplacement au relâchement. Une largeur représente au maximum deux minutes. |
| Glissement vertical et pincement | Luminosité à gauche, volume à droite, jauges latérales. Un deuxième doigt annule le geste simple et permet le zoom. |
| Direct sans retour arrière et écran verrouillé | Aucun saut sur un flux non navigable. Une fois verrouillé, un tap révèle le déverrouillage. |
| Série, panneau Épisodes | Changer de saison, vérifier le focus et la reprise, puis marquer un épisode vu ou non vu par appui long. Relancer la série pour vérifier la persistance. |
| Série, fin de lecture | Sur les deux moteurs, vérifier le compte à rebours puis le passage au prochain épisode non vu. Refaire le test après annulation, avec la lecture automatique désactivée et avec la minuterie de fin du titre. |
| Série, générique | Régler le saut dans Plus d’options, essayer Passer le générique et vérifier que le choix et le format vidéo restent propres à la série. |
| Progression | Sur fichier local compatible (Android 8.1+), vérifier les vignettes. Sur flux distant, vérifier le temps cible et l’absence de deuxième connexion vidéo. Changer la vitesse et vérifier l’heure de fin. |
| Options | Tester les gestes désactivés séparément. Vérifier les données du lecteur disponibles sans adresse média ni identifiants. |

Les horaires des autres chaînes proviennent du guide XMLTV local. La chaîne courante peut aussi utiliser Xtream. Les filtres Favoris et Récents portent sur le groupe de chaînes chargé dans le lecteur.

Répéter sur les deux moteurs. Après validation de la fusion locale, exécuter `git push origin main` si nécessaire. Pour un simple APK signé, s’arrêter ici. Le script `scripts/publish-release.sh` construit aussi macOS, pousse un tag et publie sur GitHub.
