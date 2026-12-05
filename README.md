# Carnet Duo

Application Android de prise de notes de cours pour tablette à stylet (pensée pour la Wacom MovinkPad Pro 14) :
le PDF du cours et un cahier manuscrit côte à côte.

## Fonctions (v0.1)
- Bibliothèque de cahiers par matière, recherche.
- PDF et notes côte à côte (séparateur réglable, mode PDF seul / notes seules, portrait ou paysage).
- Écriture basse latence au stylet avec Jetpack Ink : stylo à pression, surligneur, gomme (bout gomme ou bouton latéral du stylet).
- Les doigts font défiler et zoomer ; tap à deux doigts = annuler, trois doigts = rétablir. La paume n'écrit pas.
- Capture d'une zone du PDF vers les notes, avec lien vers la page source (toucher la capture du doigt).
- Papier quadrillé 5 mm, Seyès, lignes, pointillés ou blanc. Une nouvelle page s'ajoute quand on écrit sur la dernière.
- Export des notes en PDF. Ouverture d'un PDF depuis une autre appli (« Ouvrir avec » / « Partager »).

## Installer
Télécharger `CarnetDuo.apk` dans la release **latest** du dépôt, l'ouvrir sur la tablette et autoriser l'installation.

## Technique
Kotlin, Jetpack Compose (interface), vue personnalisée + `InProgressStrokesView` (Jetpack Ink 1.0) pour l'écriture,
`PdfRenderer` d'Android pour le PDF. Données stockées dans le stockage privé de l'appli (un dossier par cahier).
L'APK est compilé par GitHub Actions à chaque push sur `main`.
