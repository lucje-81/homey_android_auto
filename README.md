# Homey Auto

Je Homey-dashboards in **Android Auto**: garagepoort, lichten, thermostaat, flows en moods bedienen vanaf het scherm in
de auto.

De app praat niet rechtstreeks met Homey, maar met je webdashboard
([Homey_external_dash](https://github.com/lucje-81/Homey_external_dash)), dat via Caddy ook buitenshuis bereikbaar is.
De API-sleutel van Homey blijft daar; de app krijgt per gsm een eigen sleutel die alleen de auto-dashboards mag lezen en
alleen bedienen wat erop staat.

## Wat je nodig hebt

- Het webdashboard met auto-app-ondersteuning (versie met *Tonen in de auto-app* in het dashboardmenu), bereikbaar via
  https van buitenaf, bv. `https://luc-homey.ddns.net` en `https://luc-homeypro.ddns.net`.
- Een Android-gsm met Android 8 of nieuwer en Android Auto.

## Twee versies

| | Homey Auto Media | Homey Auto |
|---|---|---|
| In de auto | als media-app: mappen en "nummers", een tik doet de actie | met de eigen bediening van Android Auto: schakelaars, − en +, bevestigingen |
| Installeren | zelf (APK), met "Onbekende bronnen" in Android Auto | alleen via Google Play (een interne test volstaat) |

Android Auto laat zelf geïnstalleerde apps alleen toe in enkele categorieën (zoals media); smart-home-apps moeten uit
Google Play komen. Beide versies kunnen naast elkaar op de gsm staan.

## Installeren

1. Open op je gsm de [laatste release](https://github.com/lucje-81/homey_android_auto/releases/latest) en download
   `HomeyAutoMedia-….apk` (of `HomeyAuto-….apk`, zie hierboven).
2. Open het bestand. Android vraagt de eerste keer of je browser apps mag installeren: toestaan.
3. Een nieuwere versie installeer je op dezelfde manier; die komt gewoon over de oude.

## Een Homey koppelen

1. Zet in het webdashboard bij elk dashboard dat je in de auto wilt het vinkje **Tonen in de auto-app** aan (het menu
   onder de naam van het dashboard).
2. Open het webdashboard **op je gsm** → *Instellingen* → *Auto-app*. Geef de gsm een naam, controleer het adres (het
   https-adres van buitenaf) en tik op **Gsm koppelen**, daarna op **Openen in de Homey Auto-app** en **Koppelen**.
3. Doe hetzelfde voor je tweede Homey. In de auto kies je ertussen met *Wisselen*.

Zonder link: *Homey toevoegen* in de app, en het adres en de sleutel overnemen uit het webdashboard.

## In Android Auto zetten (één keer)

Apps die niet uit de Play Store komen, verbergt Android Auto tot je dat toelaat:

1. Open de instellingen van Android Auto op je gsm (Instellingen → Verbonden apparaten → Verbindingsvoorkeuren →
   Android Auto).
2. Tik onderaan 10 keer op **Versie** tot de ontwikkelaarsinstellingen aan staan.
3. Menu (⋮) rechtsboven → **Instellingen voor ontwikkelaars** → zet **Onbekende bronnen** aan.
4. Terug in de instellingen van Android Auto → **Launcher aanpassen**: vink *Homey Auto Media* aan.

Dit werkt alleen voor Homey Auto Media. Homey Auto verschijnt pas in de auto als hij uit Google Play komt.

## In de auto (Homey Auto Media)

- Je dashboards zijn de tabbladen bovenaan (met één dashboard: zijn kolommen), apparaten staan als "nummers" in de lijst,
  met hun toestand eronder.
- Een tik schakelt de garagepoort, een lamp of een stopcontact, of start een flow of mood.
- Een apparaat met meer bediening is een map: dimstanden, thermostaat hoger/lager, modi.
- Ontgrendelen en het alarm uitschakelen: twee keer tikken binnen zes seconden.
- Op het afspeelscherm staan − en + (thermostaat) of aan/uit voor het laatst gebruikte apparaat.

## In de auto (Homey Auto)

- Elke kolom van je dashboard is een **tabblad** (hooguit 4); auto's met een oudere Android Auto tonen één lijst.
- Een apparaat met alleen aan/uit (garagepoort, stopcontact) schakel je op de regel zelf. Met meer bediening (dimmen,
  thermostaat, modus, rolluik) opent een tik een eigen scherm.
- Dimmen en rolluiken gaan met vaste standen, de thermostaat met − en +.
- Een slot ontgrendelen en het alarm uitschakelen vragen eerst een bevestiging.
- Flows en moods starten met een tik.
- Wat iemand thuis verandert, zie je meteen (live-verbinding met het webdashboard).
- Tijdens het rijden toont Android Auto maar een beperkt aantal regels per lijst; de rest staat achter **Meer…**. Houd
  auto-dashboards dus kort.
- Camera's, grafieken, webpagina's en app-widgets kan Android Auto niet tonen; de bewerkmodus van het webdashboard zegt
  welke widgets wegvallen.

## Bouwen

Elke push naar `main` bouwt de app op GitHub (Actions), draait de tests en publiceert de APK als release. Zelf bouwen:
open de map in Android Studio, of `./gradlew assembleRelease`.

De tests (`app/src/test`) bouwen elk autoscherm met een voorbeeld-dashboard; de bibliotheek van Android Auto controleert
daarbij zijn eigen regels. Testen zoals in een auto kan op een pc met de
[Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu).

**Ondertekening:** de APK wordt ondertekend met `app/homey-auto.keystore`, die bewust in deze repository staat, zodat
elke build over de vorige installeert. Dat is prima voor een app die je zelf installeert; wie de repository kan lezen,
kan wel een APK maken die als update van deze app aanvaard wordt. Installeer dus alleen APK's uit je eigen releases.

## Pictogrammen

De pictogrammen in de auto zijn (deels aangepaste) [Material Icons](https://fonts.google.com/icons) van Google
(Apache-licentie 2.0).
