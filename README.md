# Citizen Guilds

Mod de gestion des guildes pour **Minecraft Java 1.21.1**, **NeoForge 21.1.215** et **Java 21**.

## Dépendance
- **Hibou Postal (`hiboupostal`) est requis** sur le serveur et les clients pour le recrutement par numéro de hibou.

## Fonctionnalites
- Donnees de guilde sauvegardees dans le monde : membres, grades, invitations, réserve de ressources et journal.
- Recrutement par numéro de hibou CitizenHibou (UUID vérifié dans le registre du mod), acceptation/refus, départ, exclusion et promotion.
- **Réserve de ressources** partagée : dépôt de l'objet tenu en main et retrait par emplacement.
- Permissions : chef/officier pour gérer la réserve et retirer; tous les membres peuvent déposer.
- **Pierre de Jade** : minerai de craft obtenu comme butin dans les coffres de donjons, fondu en lingots. Ce n'est jamais une monnaie et n'a aucune valeur de paiement.
- **Armure complète en Jade** : casque, plastron, jambières et bottes, avec protection de haut niveau.
- Butin Jade ajouté aux coffres de donjons vanilla ciblés et aux tables de butin de mods dont le chemin contient dungeon, catacomb ou crypt.
- Aucune génération de minerai dans les grottes ou le monde ouvert.
- Menu de guilde médiéval accessible avec **N** (onglets Accueil, Membres, Réserve, Donjon, Journal, Admin) : chaque bouton agit directement sur le serveur, la réserve affiche les vrais objets, les membres hors ligne sont gérables (promouvoir, exclure), et le menu se met à jour toutes les 5 secondes.
- Ramassage automatique de la ressource configurée vers la réserve de ressources de la guilde du joueur. Le système est générique et pourra accueillir d'autres minerais dans de futures extensions.
- Ressource à dépôt automatique configurable par un administrateur avec `/guild resourceitem namespace:objet` (par défaut `citizenguilds:raw_jade`).
- Annuaire des guildes et renommage par le chef.
- Compilation automatisée via GitHub Actions.

## Obtention et fabrication de la Jade
Le minerai brut `citizenguilds:raw_jade` est ajouté avec 12 % de chance aux coffres de donjons ciblés : donjons simples, mines abandonnées, couloirs/croisements de forteresse et cité antique. Les tables de butin de mods sont aussi prises en compte si leur chemin contient dungeon, catacomb ou crypt. La Pierre de Jade est une ressource de fabrication, jamais une monnaie : aucun achat, paiement, prix ou solde monétaire n'utilise la Jade.
Le minerai ne se génère pas dans le monde et ne se mine pas. Fondez-le dans un four ou un haut fourneau pour obtenir `citizenguilds:jade_ingot`. Les lingots servent à fabriquer les quatre pièces d'armure et à réparer l'équipement.

## Commandes de guilde
- `/guild create <nom>`
- `/guild invite <numero_hibou>` : invite le joueur correspondant au numéro CitizenHibou
- `/guild accept` : accepte une invitation reçue
- `/guild refuse` : refuse une invitation reçue
- `/guild list` et `/guild info`
- `/guild rename \"Nouveau nom\"`
- `/guild deposit` et `/guild withdraw <emplacement> [quantite]` pour la réserve de ressources
- `/guild promote <joueur>`, `/guild kick <joueur>`, `/guild leave`, `/guild disband`
- `/guild resourceitem <namespace:objet>` (administrateur) et `/guild jadeinfo`

## Réserve de ressources et extensions
La réserve stocke des objets physiques, pas de monnaie. La Pierre de Jade peut y être déposée comme minerai de fabrication. Les statistiques peuvent compter les quantités de minerais stockées, mais jamais les traiter comme une richesse. Le mécanisme de dépôt automatique est basé sur un identifiant d'objet configurable afin de permettre l'ajout d'autres minerais et matériaux de craft dans de futures extensions.

## Installation
Installez **Hibou Postal (`hiboupostal`)** et **Citizen Guilds** dans le dossier `mods` du serveur et de chaque client. Les deux mods sont nécessaires pour l'intégration des numéros de hibou.

## Donjons de guilde

Le système de donjon utilise une dimension dédiée `citizenguilds:dungeon` (redémarrage complet du serveur après installation). Le terrain du monde principal n'est jamais creusé : seule la porte (petit monument) est posée puis retirée.

### Cycle automatique
1. Toutes les `interval` minutes (30 par défaut, première porte ~2 min après le démarrage), une **porte ancienne** apparaît sur un terrain naturel et plat de la zone autorisée (X ≥ minX, Y ≥ minY, Z ≥ minZ). La recherche se fait autour des joueurs présents dans la zone, sinon sur du terrain déjà généré de la zone (jamais de génération de nouveaux chunks). En cas d'échec, nouvel essai chaque minute.
2. **Le premier membre d'une guilde qui fait clic droit sur la porte ouvre l'expédition** pour sa guilde et entre. Les autres membres de la guilde le rejoignent par la même porte.
3. Trois salles : zombies/araignées, squelettes/husks avec pièges runiques, puis le Gardien des profondeurs. Une seule vie.
4. Victoire ou défaite : retour automatique à la surface 20 secondes plus tard, la porte disparaît et la suivante est programmée.
5. Une porte que personne n'utilise se referme après 2 heures. Une expédition abandonnée (personne dans le donjon pendant 10 min, ou personne entré après 5 min) est fermée automatiquement.

### Commandes administrateur
### Les quatre donjons (instances géantes)

Chaque expédition tire un des quatre lieux du massacre (jamais deux fois de suite le même) :

| Thème | Salles |
|---|---|
| **Bibliothèque des Mille Veilles** (`bibliotheque`) | Vestibule des Scribes, Salle des Copistes, Rayonnages Interdits, Grand Scriptorium |
| **Château de Valmorne** (`chateau`) | Cour d'Honneur, Salle du Banquet, Salle des Gardes, Salle du Trône |
| **Sanctuaire des Larmes** (`sanctuaire`) | Parvis des Pèlerins, Bassin des Offrandes, Nef des Pèlerins, Cœur du Sanctuaire |
| **Cathédrale de l'Aube Cendrée** (`cathedrale`) | Narthex, Nef, Transept, Chœur |

- Plan commun d'environ 55 × 230 blocs : hall d'entrée, trois grandes salles (16, 18 et 24 blocs de haut) reliées par des galeries, une herse fermée entre chaque salle qui s'ouvre quand la vague est vaincue.
- Une vague ne se lève que lorsque le groupe entre dans sa salle ; vague 2 avec les dalles piégées, vague 3 = boss.
- Construction progressive (quelques millisecondes par tick) : le serveur ne gèle pas ; si le serveur redémarre pendant la construction, elle reprend.
- **Bande son de l'histoire** (sons vanilla, compatible joueurs console/Geyser, sans pack de ressources) : récit du massacre en titres et dans le chat à chaque salle, scène sonore à l'entrée (alarme, portes enfoncées, cris, gens qui fuient en courant, pleurs, battements de cœur), échos aléatoires de cris, sanglots et chuchotements, ambiance propre au lieu (feu et pages, chaînes et épées, gouttes d'eau, cloches), complainte lente aux blocs musicaux et disque « 11 » dans la salle du boss.
- `/guild dungeon theme` : voir le thème ; `/guild dungeon theme <bibliotheque|chateau|sanctuaire|cathedrale|aleatoire>` : imposer le lieu des prochaines expéditions.

- `/guild dungeon autostatus` : état du cycle automatique et raison du dernier échec de recherche.
- `/guild dungeon spawnnow` : fait apparaître une porte tout de suite.
- `/guild dungeon autoscan true|false`, `/guild dungeon interval <minutes>`, `/guild dungeon reward <quantite>`.
- `/guild dungeon min <x> <y> <z>` : zone autorisée.
- `/guild dungeon scan` puis `/guild dungeon portal create` : placement manuel ; `/guild dungeon portal remove`, `/guild dungeon reset`.
- `/guild dungeon start [guilde]`, `/guild dungeon end`, `/guild dungeon status`, `/guild top dungeons`.

Tout cela est aussi disponible dans l'onglet **Admin** du menu (touche N).


## Chefs des guildes (validation des créations)

- Fonder une guilde (menu N ou `/guild create "Nom" <numéro de hibou>`) envoie une **demande** avec le numéro de hibou du joueur (vérifié : ce doit être le sien), pour que le chef des guildes le contacte ; la guilde n'existe qu'une fois acceptée.
- Les **chefs des guildes** (et les administrateurs OP 2) voient l'onglet **Chef des guildes** du menu N : Accepter / Refuser chaque demande. Ils sont prévenus en jeu à chaque nouvelle demande et à leur connexion.
- Le demandeur est prévenu de la décision (même hors ligne, à sa prochaine connexion) et peut annuler sa demande.
- `/guild chef add <joueur>` / `/guild chef remove <joueur>` (OP 2) : donner ou retirer le droit (fonctionne aussi pour un joueur hors ligne déjà venu sur le serveur).
- `/guild chef list` : liste des chefs des guildes.
- Sans menu (joueurs Bedrock) : `/guild demandes`, `/guild demande accepter <guilde>`, `/guild demande refuser <guilde>`, `/guild demande annuler`.


## Protection des bases et pillage

Dès qu'un Citihub est posé, une **zone protégée** couvre la base plus **10 blocs** autour (sur toute la hauteur). Dans cette zone, seuls les membres de la guilde (et les admins) peuvent casser, poser, ouvrir les coffres et portes, utiliser des seaux ou toucher aux cadres et porte-armures. Les explosions n'y détruisent rien.

### Piller une base
1. Un joueur d'une autre guilde pose un **Citizen Pilleur** (`citizenguilds:citizenpilleur`) juste à côté du Citihub (2 blocs maximum).
2. Une barre de progression de **2 minutes** apparaît pour les membres de la guilde attaquée et les joueurs proches : c'est la corruption de la protection.
3. Si un défenseur casse le pilleur avant la fin, le pillage échoue.
4. Sinon la protection est **corrompue pendant 30 minutes** : la base peut être pillée. Elle se restaure ensuite d'elle-même et ne peut plus être pillée pendant **2 heures**.

Le Citihub lui-même ne peut jamais être cassé par une autre guilde. Le Citizen Pilleur se fabrique uniquement à l'établi de menuiserie (Citizen Menuiserie 1.3.0 ou plus) : 8 bûches de chêne noir, 4 obsidiennes, 6 lingots de fer, 2 perles de l'Ender.

### Réglages (admin, aussi dans l'onglet Admin du menu N)
- `/guild pillage info` : réglages et état de sa base.
- `/guild pillage zone <blocs>`, `/guild pillage timer <secondes>`, `/guild pillage duree <minutes>`, `/guild pillage delai <minutes>`.
- `/guild pillage restaurer <guilde>` : annule un pillage et rétablit la protection.
