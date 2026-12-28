# PS2 MOBILE Ultimate

Écosystème Android en cours, fondé sur le moteur open source **ARMSX2**, lui-même dérivé de
[PCSX2](https://github.com/PCSX2/pcsx2). Le dépôt conserve l’application Android existante
et son cœur natif au lieu de remplacer l’émulation par une maquette.

## État

| Domaine | Statut | Détail |
| --- | --- | --- |
| Phase 1 — audit/fondations | EN COURS | Audit de l’app et du réseau commencé; base ARMSX2 intégrée. Le JDK 21 est installé, mais le build local ne résout pas AGP 9.2.1 car le proxy DNS bloque Google Maven. |
| Émulation PS2 | EN COURS | Cœur ARM64 C++ existant; aucun test sur Galaxy A05 dans cet environnement. |
| Contrôles | EN COURS | Contrôles tactiles, mappages, skins et entrées de manettes présents dans la base. |
| PS2 MOBILE téléphone | EN COURS | Base réutilisée, identifiant `com.ps2mobile.app`; pas encore validée localement. |
| Accueil et orientation | EN COURS | Un accueil paysage de type console avec jaquette sélectionnée, rangée horizontale et lancement réel est intégré à la bibliothèque; les vues Grille/Liste/Étagère restent disponibles. L’orientation de jeu par titre reste disponible. |
| PS2 MOBILE TV (`com.ps2mobile.tv`) | EN COURS | Découverte LAN et réception WebRTC présentes; l’application demande la permission réseau local sur Android 17+. L’état « image affichée » attend la première frame rendue; le premier paquet audio reçu est indiqué séparément. La session peut être arrêtée depuis l’écran de réception et les connexions remplacées sont fermées. Le build CI antérieur du commit `9060ef4` a réussi, mais les changements locaux actuels restent non compilés et aucun essai sur téléviseur physique n’a été fait. |
| Switch TV / multijoueur 4 joueurs | EN COURS | Le rôle `tv` demande l'approbation de l'hôte et reçoit le flux sans occuper de port manette; le téléphone qui rejoint en Wi-Fi négocie une session de commandes sans piste vidéo/audio et affiche sa manette tactile après attribution. L'hôte affiche un code Wi-Fi à six chiffres, vérifié par défi-réponse PBKDF2/HMAC, limite les erreurs par adresse, puis doit approuver l'appareil. L'hôte choisit 2/3/4 places puis assigne le téléphone à J2, J3 ou J4 (J3/J4 exigent Multitap). Une seule session distante reste prise en charge; l'affichage TV simultané et les connexions de plusieurs manettes restent à implémenter. |

Le dépôt source examiné est [ARMSX2/ARMSX2](https://github.com/ARMSX2/ARMSX2), branche `master`,
commit `6812270467`. Son code principal est sous GPL-3.0 (`COPYING.GPLv3`); les licences des
dépendances et ressources tierces restent incluses dans leurs répertoires respectifs.

## Résultats de l’audit technique

- Le cœur partagé est dans `pcsx2/` et `common/`; le point d’entrée natif Android est
  `platforms/android/app/src/main/cpp/native-lib.cpp`, relié par JNI. CMake Android réutilise ces
  sources du dépôt au lieu d’un second cœur.
- Configuration amont épinglée : Gradle 9.4.1, Android Gradle Plugin 9.2.1, Kotlin/Compose
  Compiler 2.4.0, compile/target SDK 37, min SDK 26, NDK 29.0.14206865, ABI `arm64-v8a`.
- WebRTC est déjà une dépendance (`io.getstream:stream-webrtc-android:1.3.10`); les notices de
  licence Android/WebRTC sont dans `app/src/main/assets/licenses/android.html` (Stream wrapper
  Apache-2.0, libwebrtc BSD). Aucune dépendance nouvelle n’a été ajoutée.
- Le commentaire d’en-tête du CMake Android amont indique lui-même que cette entrée n’a pas été
  compilée contre un NDK Android réel. Le workflow amont a néanmoins validé son job Android APK
  pour le commit audité `68122704675408cfb032120f91aada0998003a91` (run 52063928271). Le build local
  de ce projet reste bloqué avant configuration : téléchargement du JDK 21 épinglé refusé par
  `api.foojay.io`; aucun SDK/NDK ni appareil n’est installé. Les modifications d’identité du projet
  ne sont donc pas encore **validées** par une compilation de ce dépôt.

### Comparatif des contrôles open source

| Option examinée | Licence / code | Décision |
| --- | --- | --- |
| Contrôles ARMSX2 | GPL-3.0; Compose, profils tactiles persistés, édition de position/taille, mappages par jeu, manettes Android, vibration et routage multitap natif | **Réutiliser** : déjà intégré au moteur et couvre le besoin sans nouvelle dépendance. |
| [Moonlight Android](https://github.com/moonlight-stream/moonlight-android) | GPL-3.0; `VirtualController` / `VirtualControllerElement` sont des vues liées à son `ControllerHandler` et au protocole GameStream | Ne pas copier : UI non autonome et mauvais protocole; utile comme comparaison, mais redondant. |
| [RetroArch](https://github.com/libretro/RetroArch) | GPL-3.0; overlays C liés à l’API libretro | Ne pas copier : autre architecture d’entrée et pas de gain face aux contrôles Compose existants. |

## Architecture réutilisée

- Application Android Kotlin avec Jetpack Compose dans `platforms/android/app`.
- Cœur PS2 C++ et pont JNI dans `platforms/android/app/src/main/cpp`, liés aux sources PCSX2.
- Bibliothèque de jeux, import de fichiers, configuration BIOS utilisateur, cartes mémoire et
  fonctions de sauvegarde déjà présentes dans la base amont.
- Contrôles tactiles et gestion des entrées Android déjà implémentés (`ui/touch`, `input`); aucune
  bibliothèque externe de manette n’est ajoutée pour l’instant.
- Le remote play amont est une session à deux appareils : l’hôte émule et diffuse vidéo/audio,
  le client reçoit le flux et joue en P2 via WebRTC. La connexion utilise la découverte réseau
  local ou un code échangé manuellement; le débit local est fixe, le débit en ligne s’adapte.
- ARMSX2 possède aussi `TvRemoteActivity` pour piloter le jeu affiché sur un écran externe connecté
  au téléphone, et `SecondScreen` pour des statistiques sur un second écran Android. Ni l’un ni
  l’autre n’est une application réceptrice TV sur réseau.
- En LAN, ARMSX2 découvre le service `_armsx2rp._tcp`; son protocole a une seule manette distante
  (P2). Le code de lobby à six caractères utilise un service Cloudflare, donc dépend d’Internet.
  Il ne fournit pas le pairage local hors ligne, le rôle TV sans manette, ni les P3/P4.
- Le flux amont limite l’image à 1280×720; il utilise H.264 matériel quand disponible, avec VP8 en
  repli. Le débit Wi-Fi local est actuellement fixe à 10 Mbit/s; celui du mode en ligne varie de
  1 à 12 Mbit/s. La capacité de décodage et la qualité TV doivent être vérifiées sur chaque modèle.
- La signalisation locale est du JSON sur TCP. Chaque session Wi-Fi affiche un code aléatoire à six
  chiffres; le client répond à un défi nonce par preuve PBKDF2/HMAC sans envoyer le code en clair.
  Cinq erreurs par adresse déclenchent une pause d'une minute, et l'hôte doit encore approuver le
  rôle et le port manette. Le code court reste limité en entropie : ne le partagez qu'avec les
  appareils de confiance. En ligne, STUN/UPnP est utilisé et aucun relais TURN n’est intégré;
  certaines topologies réseau ne peuvent donc pas se connecter.
- Ce n’est pas encore le mode demandé : récepteur TV sans rôle de manette, hôte affichant P1, ni
  sessions avec trois téléphones supplémentaires ne sont établis par cette fonction. La
  dépendance WebRTC 1.3.10 est déjà dans le catalogue Gradle; aucune dépendance n’a été ajoutée.

## Applications cibles

- Téléphone : application Android existante, nom « PS2 MOBILE », `applicationId` par défaut
  `com.ps2mobile.app`.
- Télévision : module Android TV indépendant `:tv-app`, nom « PS2 MOBILE TV », package
  `com.ps2mobile.tv`. Il ne contient aucun cœur natif d’émulation. Il découvre les hôtes ARMSX2,
  demande le code local à six chiffres (avec saisie d’adresse IP en secours) ou accepte un code de
  lobby, et reçoit la piste vidéo WebRTC avec l’audio PCM en canal de données.
- Le code est actuellement dans un seul module Android `:app`; la séparation `phone-app`, `tv-app`
  et `shared` devra se faire sans casser le cœur JNI ni la réception WebRTC existante.

## Construire l’application Android

Installer un JDK, Android SDK/NDK et CMake compatibles avec les versions épinglées dans
`platforms/android/app/build.gradle.kts` et `platforms/android/gradle/libs.versions.toml`, puis :

```sh
cd platforms/android
./gradlew :app:assembleGithubDebug
```

Le workflow `.github/workflows/android-debug.yml` laisse Gradle résoudre le compile SDK et exécute
en parallèle les jobs téléphone et TV. Le build téléphone plafonne les workers Gradle et CMake
pour limiter la pression mémoire/CPU; le job TV ne compile pas le cœur natif. Le run
`52174703707` a échoué après 65 minutes avec l’annotation GitHub « hosted runner lost communication
with the server »; aucun log de compilation n’a été conservé. Le run parallèle `52183764077` a
ensuite identifié une référence d’icône Android TV vers une ressource mipmap inexistante; elle a
été redirigée vers le drawable présent dans le module. Le prochain run doit confirmer le build des
deux APK.

L’identifiant par défaut est `com.ps2mobile.app` et le nom affiché est « PS2 MOBILE ».
L’application exige le BIOS extrait par l’utilisateur de sa propre console; aucun BIOS ni jeu
commercial n’est fourni.

Le Galaxy A05 (Helio G85 / Mali-G52 MC2) est l’appareil de référence, pas une garantie de fluidité :
les performances et la compatibilité doivent être mesurées jeu par jeu. Aucune compilation APK ni
validation sur appareil n’a été réalisée dans cette session.
