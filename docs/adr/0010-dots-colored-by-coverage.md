# Reading dots are colored by coverage, not by carrier

Reading maps used to color each dot by whose network carried it (T-Mobile magenta, AT&T light blue, Verizon red, a lighter shade when roaming) and show strength by dot size. Users read color first and wanted to see coverage at a glance, and size differences were hard to see on a phone, so dots are now colored by Color Band, the same colors as the hex maps; every cellular dot is the same size, and a white center marks roaming. The carrier is still in the layer name, so layers can be compared side by side, and in each dot's details; SIM 1 stays a dot and SIM 2 a diamond so two SIMs at one spot stay apart.

At the same time, dots carry no text: KML placemarks have no name and Trail Points on TAK have an empty callsign with labels off, because ATAK draws names next to every dot and a zoomed-out drive was covered in text. The moving Live Marker keeps a short label (the SIM and carrier) and Problem Points keep theirs, since those are the points worth finding on a busy map.

Because the carrier is no longer shown by color, its name matters more, and phones sometimes give a wrong or unhelpful one ("T-Satellite"). The user can choose each SIM's carrier at Start; it is saved in every reading as `carrierChosen` beside the phone's name (`carrier`), and the shared rules prefer it. Old drives have no choice and keep the phone's name, and they get the new look automatically because the look is worked out from the raw readings.

## Considered options

- **Keep carrier colors and add a coverage outline**: two color meanings on one dot was harder to read than either alone.
- **Color by coverage and size by carrier**: size does not read as a category.
- **Replace the recorded `carrier` with the chosen name**: loses what the phone reported; keeping both costs one field.

## Update (app 0.21.0, viewer 0.12.0)

KML placemarks now carry a name again: ATAK showed "Unnamed" and no details when a dot or coverage line was tapped. TAK files keep few dots now (only where the coverage line changes into or out of a dead zone or Degraded), so a name per dot no longer buries the map in text. Google Earth hides the dot names (LabelStyle scale 0). Trail Points on TAK keep their empty callsign.
