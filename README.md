<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHSit

*S'asseoir, s'allonger, ramper, tournoyer et s'asseoir sur la tête des autres, sans entité ni abus.*

<img src="https://img.shields.io/badge/Paper-26.4-f2a900?style=for-the-badge" alt="Paper 26.4"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale%20%C2%B7%20Lobby-3aa655?style=for-the-badge" alt="SkyHand Opale · Lobby">

</div>

---

## Présentation

Rien n'est posé dans le monde : le siège est un **faux véhicule invisible envoyé en paquets** (packetevents) aux seuls joueurs qui voient la scène, les fesses exactement au niveau du bloc. Pas d'entité serveur, pas d'événement de monture, donc rien à compter, à nettoyer ou à voler, et les flags WorldGuard `ride` et `interact` ne gênent pas.

| Fonction | Comment | Permission |
|---|---|---|
| **Assis** | clic droit les deux mains vides sur un escalier, une dalle ou un tapis (liste configurable), ou `/sit` | clic : `shsit.sit` (tous), `/sit` : `shsit.use.sit` |
| **Couché** | `/lay` | `shsit.use.lay` |
| **Spin** | `/spin` (pose de trident) | `shsit.use.spin` |
| **Ventre** | `/bellyflop` (à plat ventre, immobile) | `shsit.use.bellyflop` |
| **Ramper** | `/crawl` | `shsit.use.crawl` |
| **Sur la tête d'un joueur** | clic droit les deux mains vides sur lui, `/sit playertoggle` pour refuser | `shsit.playersit` (tous) |
| **Sur un meuble** | clic droit sur un siège fait d'entités par un autre plugin (BlockDisplayCreator), qui lance `/shsit seat` par la console | `shsit.sit` (tous) |

Se relever : accroupi (maj) ou retaper la commande. Un tapis posé sur une dalle haute (banc) se vise aussi en cliquant la dalle qui le porte. Sur un escalier, le joueur est tourné vers le côté ouvert.

Utilisé sur : **Opale · Lobby**.

Avec **PlaceholderAPI** (facultatif) : `%shsit_pose%` donne la pose du joueur (`sit`, `lay`, `spin`, `bellyflop`, `crawl`, `playersit`, vide s'il n'est pas posé) et `%shsit_assis%` vaut `true` quand il est assis (sur un bloc, sur place ou sur la tête d'un joueur). Un autre plugin peut ainsi tenir compte d'un joueur assis (énigme de présence SHEnigmes, condition de dialogue...).

## Dépendances

- Obligatoires : `packetevents`
- Optionnelles : `WorldGuard`, `SuperiorSkyblock2`, `PlaceholderAPI`

## Comment c'est fait

- **Spin** : pose de trident envoyée en paquets, sans siège (un passager est toujours dessiné jambes pliées) : le joueur flotte 0,6 bloc au-dessus de la surface (le corps tourne à plat autour des pieds) et tient sur place par ses attributs (vitesse, saut et gravité à zéro, modificateurs transitoires).
- **Assis** : un `item_display` fantôme (sans modèle) est envoyé avec le joueur comme passager. Le serveur place le joueur 0,6 bloc sous la surface du siège, ce qui met les fesses au niveau du bloc, et ne le voit plus bouger : comme il ignore que le joueur est assis, sa gravité est coupée pendant la pose (modificateur transitoire), sinon un banc suspendu au-dessus du vide le ferait tomber à chaque tick et sa pose basculerait entre couché et accroupi.
- **Couché** : les spectateurs reçoivent la pose de sommeil du joueur, avec un lit fantôme enterré en bas du monde qui donne le sens du corps (la pose part avant le lit, sinon le client poserait le joueur sur ce lit). Le joueur lui-même reçoit une copie couchée de lui (même skin, même équipement, hors de la liste des joueurs) et sa caméra s'y installe comme celle d'un spectateur : vue du lit en première personne, tout son corps allongé en F5. Tant que la caméra n'est pas lui, son client ne dessine plus son propre joueur et n'envoie plus sa position, le serveur le garde donc exactement où il est posé. Une barre d'action rappelle de s'accroupir pour se relever.
- **Ramper, bellyflop** : vraie nage côté serveur, plus un plafond invisible au-dessus de la tête (shulker invisible en paquets, chez le joueur seul) qui force le client à se baisser, sans rien de visible même en F5. Le bellyflop gèle en plus la vitesse.
- **Sur la tête** : vraie monture sur le joueur porteur, pour que WorldGuard (`ride`) et le parkour la voient. Jusqu'à trois joueurs empilés (réglable). Le porteur lit dans sa barre d'action qui vient de monter et comment faire descendre (`carried` dans `messages.yml`).
- Les spectateurs sont recalculés en continu (arrivée dans la zone, départ, invisibilité).

## Protections

| Abus | Réponse |
|---|---|
| Traverser un mur en s'asseyant puis en se relevant | Le clic doit viser le siège sans bloc au milieu (rayon depuis les yeux), le chemin du corps jusqu'au siège doit être libre, la portée est limitée. À la relève, le joueur est replacé sur un sol libre **visible depuis le siège**, jamais de l'autre côté d'un mur : son point de départ (celui d'avant le premier siège s'il passe d'un siège à l'autre), sinon le sol sous ce point (clic en sautant), sinon le sol réel le plus proche autour du siège (tapis, dalle, escalier), et faute de mieux le dessus du siège lui-même. Il n'est jamais laissé dans le bloc du siège. |
| Serveur arrêté brutalement pendant une pose | Le point où relever le joueur est noté sur lui pendant la pose : à sa reconnexion, il est relevé au lieu de traverser le sol. |
| Bouger alors qu'on est posé (client modifié) | Le serveur ne voit plus bouger un joueur posé : une dérive est recalée, un vrai déplacement met fin à la pose et ramène le joueur là où il se tenait debout. Le bellyflop ramène celui qui avance. |
| Spammer pour décaler la position | Délai entre deux poses, une pose par joueur, une personne par bloc. |
| Entrer dans une zone interdite en étant porté, ou en rampant | Le joueur assis sur une tête est descendu, et celui qui rampe relevé, dès que la région ou l'île où il arrive l'interdit. Le joueur porté descend aussi quand le porteur s'accroupit, meurt ou passe en spectateur. |
| S'asseoir sur l'île d'un autre | Le privilège d'île « S'asseoir » (SuperiorSkyblock2) décide de toutes les poses sur l'île, sièges des décorations compris : donné par défaut à tous les rôles, visiteurs compris, le chef de l'île le règle par rôle ou par joueur dans le menu des permissions de l'île. L'île du spawn est publique. |
| Se poser là où c'est interdit | Un flag WorldGuard par fonction (voir plus bas). |
| Téléportation, mort ou déconnexion posé | La pose s'arrête avant, le joueur n'est jamais ramené sur le siège. |
| Autre plugin qui refuse le déplacement vers le siège (région fermée, parcours) | Pas de pose : le joueur reste debout où il était. |
| Support cassé, déplacé ou remplacé | Le joueur est relevé tout de suite. |
| Se poser sous un plafond bas, dans l'eau, en vol, en planeur, au lit | Refusé. |

## WorldGuard

Un flag d'état (`allow` / `deny`) par fonction :

| Flag | Fonction |
|---|---|
| `sit` | s'asseoir (clic et `/sit`) |
| `pose` | `/lay`, `/bellyflop`, `/spin` |
| `crawl` | `/crawl` |
| `playersit` | s'asseoir sur un joueur |

```
/rg flag spawn sit deny
/rg flag mon_salon sit allow
/rg flag -w spawn __global__ sit allow
```

Seul un flag réellement posé sur une région (ou sur la région `__global__` du monde) décide, avec la priorité WorldGuard habituelle (à égalité, `deny` l'emporte). Le flag de `__global__` ne compte que là où aucune région ne pose le sien : avec `sit` et `pose` en `allow` sur `__global__` d'un monde, les bancs et les poses marchent partout dans ce monde, sauf dans les régions qui les gardent en `deny`. Sans flag, il faut pouvoir construire dans la région ; le contournement WorldGuard compte, mais pas contre un `deny` explicite (seul `shsit.bypass` passe outre).

Les poses ne créent aucune monture : les flags `ride` et `interact` n'ont donc aucun effet sur elles. Un flag `allow` rend même possible de s'asseoir dans une région protégée par `interact: deny` (le clic annulé par WorldGuard est traité quand la région dit `allow`).

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/sit` | — | S'asseoir sur place, ou se relever en la retapant. | `shsit.use.sit` |
| `/sit playertoggle` | — | Interdire ou autoriser qu'on s'asseye sur soi. | aucune |
| `/lay` | — | S'allonger, ou se relever. | `shsit.use.lay` |
| `/spin` | — | Tournoyer sur place, ou s'arrêter. | `shsit.use.spin` |
| `/bellyflop` | — | S'allonger sur le ventre, ou se relever. | `shsit.use.bellyflop` |
| `/crawl` | — | Ramper, ou se relever. | `shsit.use.crawl` |
| `/shsit reload` | — | Recharge `config.yml` et `messages.yml` ; si un fichier est illisible, l'ancienne configuration reste active. | `shsit.admin.reload` |
| `/shsit list` | — | Liste les joueurs posés, avec leur pose et leur monde. | `shsit.admin.list` |
| `/shsit stand <joueur>` | — | Relève un joueur posé. | `shsit.admin.stand` |
| `/shsit seat <joueur> <x> <y> <z> [orientation] [hauteur] [avancée] [places]` | — | Assoit le joueur en ce point, avec les règles d'un clic sur un escalier. Voir « Meubles d'autres plugins ». | `shsit.admin.seat` |

Les permissions `shsit.use.*` sont `op` par défaut ; la commande vérifie elle-même la permission, y compris sous la forme `/shsit:sit`. Les sous-commandes de `/shsit` fonctionnent aussi depuis la console.

## Meubles d'autres plugins

Un siège qui n'est pas un bloc (chaise, fauteuil, trône faits d'entités d'affichage par BlockDisplayCreator) s'assoit avec `/shsit seat`, lancé par la console depuis la commande de clic du meuble :

```yaml
interactions:
  interaction:
    command:
    - /shsit seat %player% %customblock_x% %customblock_y% %customblock_z% %customblock_yaw% 0.525 -0.194
    command-source: CONSOLE
```

- `x y z` : un point du meuble, ici le centre de son sol que donne BlockDisplayCreator ; `orientation` : là où regarde le joueur assis, ici celle du meuble (`~` = aucune : le joueur regarde du côté d'où il vient) ; `hauteur` : le dessus de l'assise au-dessus de ce point ; `avancée` : vers l'avant du meuble (négative = vers le dossier). Les trois derniers sont facultatifs, en blocs.
- `places` (facultatif, après l'avancée) : un meuble à plusieurs places, un canapé. Leurs décalages sur le côté en blocs, séparés par des virgules, positif = à droite d'un joueur assis : `... %customblock_yaw% 0.6 -0.138 -0.383,0.383`. Le joueur prend la place libre la plus proche de lui ; si toutes sont prises, « Cette place est déjà occupée ». Sur un meuble, une place se compte par point (à 0,4 bloc près) et non par bloc : deux places peuvent tenir dans le même bloc.
- Mêmes règles qu'un clic sur un escalier : `shsit.sit`, mondes, flag `sit`, île, accroupi = pas de pose, une personne par place (« Cette place est déjà occupée »), rien entre les yeux et le siège ni entre le corps et le siège, place pour la tête. Un objet en main ne gêne pas (rien n'est posé en cliquant un meuble).
- Le siège tient tant que l'entité qui le porte existe (zone de clic, collision ou porte-armure sous l'assise) : meuble cassé, le joueur se relève, sur son point de départ comme ailleurs.
- Une orientation illisible (placeholder non remplacé par une version trop ancienne du plugin du meuble) est signalée une fois dans la console et le joueur regarde du côté d'où il vient.

## Privilège d'île

SHSit enregistre le privilège SuperiorSkyblock2 `SIT`, affiché « S'asseoir » dans le menu des permissions de l'île. Il décide de s'asseoir (escaliers, dalles, tapis, sièges des décorations), de s'allonger, de ramper, de tournoyer et de monter sur la tête d'un joueur, sur l'île seulement. Il faut le lister dans `island-roles.guest.permissions` de SuperiorSkyblock2 pour qu'il soit accordé par défaut à tous les rôles, et ajouter son entrée `SIT` à `menus/permissions.yml`. Le mode contournement des administrateurs (`/is admin bypass`) passe toujours.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shsit.sit` | S'asseoir d'un clic droit sur un bloc. | `true` |
| `shsit.playersit` | S'asseoir d'un clic droit sur un joueur. | `true` |
| `shsit.use` | Les cinq commandes de pose (parent de `shsit.use.<nom>`). | `op` |
| `shsit.use.sit` | Utiliser `/sit`. | `op` |
| `shsit.use.lay` | Utiliser `/lay`. | `op` |
| `shsit.use.spin` | Utiliser `/spin`. | `op` |
| `shsit.use.bellyflop` | Utiliser `/bellyflop`. | `op` |
| `shsit.use.crawl` | Utiliser `/crawl`. | `op` |
| `shsit.bypass` | Se poser malgré les protections d'île et de région. | `op` |
| `shsit.admin` | Toutes les sous-commandes de `/shsit` (parent de `shsit.admin.<sous-commande>`). | `op` |
| `shsit.admin.reload` | `/shsit reload`, recharge `config.yml` et `messages.yml`. | `op` |
| `shsit.admin.list` | `/shsit list`, liste des joueurs posés. | `op` |
| `shsit.admin.stand` | `/shsit stand`, relève un joueur posé. | `op` |
| `shsit.admin.seat` | `/shsit seat`, assoit un joueur en un point (commande de clic d'un meuble d'un autre plugin, lancée par la console). | `op` |

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/SHSit/
├── <a href="src/main/resources/config.yml">config.yml</a>
└── <a href="src/main/resources/messages.yml">messages.yml</a>
</pre>

`config.yml` contient les mondes autorisés, le délai, la portée, les fonctions actives, l'empilement des joueurs et la liste des blocs ; `messages.yml` tous les textes. Les clés sont expliquées en commentaire. `settings.debug: true` écrit dans la console la raison de chaque refus et la décision de WorldGuard.

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le pom parent et les classes communes viennent de [SHSocle](https://github.com/CryLegende/SHSocle) : `mvn install` dans son dossier avant la première compilation.

Le jar est généré dans `target/`. packetevents est requis ; WorldGuard 7.0.20 et SuperiorSkyblock2 sont facultatifs.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>
