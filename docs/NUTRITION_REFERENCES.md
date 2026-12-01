# Nutrition reference values

Reference comparisons are opt-in. The initial profile is `none`, never inferred from the name or login. Built-in groups explicitly cover **healthy adults aged 31–50**, male or female, excluding pregnancy/lactation. Other users can enter manual targets; those targets remain distinct from scientific reference values. A low diary estimate is not a biochemical deficiency diagnosis.

Primary sources, checked 2026-12-01:

- [National Academies / IOM DRI summary, 2011](https://www.nationalacademies.org/read/13050/chapter/24): adult RDA/AI, total fibre, calcium/vitamin D update and form-specific upper limits. These tables collect the 1997–2011 reports. Units are normalized explicitly (copper µg to mg; fluoride mg to µg; phosphorus/choline g to mg where needed).
- [NIH ODS potassium](https://ods.od.nih.gov/factsheets/Potassium-HealthProfessional/): updated NASEM 2019 adult AI, 3400/2600 mg. Do not use the superseded 4700 mg AI.
- [NASEM sodium 2019](https://www.nationalacademies.org/read/25353/chapter/15): adult AI 1500 mg and CDRR 2300 mg. CDRR is not UL.
- [NIH ODS magnesium](https://ods.od.nih.gov/factsheets/Magnesium-HealthProfessional/): supplemental/medicinal UL excludes ordinary food magnesium.
- [NIH ODS reference overview](https://ods.od.nih.gov/healthinformation/nutrientrecommendations.aspx): distinction between RDA, AI and UL.

`NutritionReferences` keeps forms separate: vitamin A RAE versus retinol, folate DFE versus total folate versus folic acid, and niacin versus NE. It does not infer equivalents from incomplete composition. No RDA percentage is displayed for plain niacin against an NE requirement. Unknown source nutrients are still tracked using source IDs and original units.

Upper comparisons cover only explicitly supported form/scope mappings. Vitamin E cannot be automatically assessed completely without identifying all added/fortified alpha-tocopherol. B6 and selenium have materially different upper limits among reference systems; this version does not label a high dose safe using an old, larger limit. Absence of a warning is not a safety conclusion. A measured known contribution exceeding a supported limit is shown even when the rest of the diary is incomplete.

Energy target: editable maintenance estimate from the actual **total** daily expenditure for at least 7 of the preceding 14 finished days. Active expenditure is never added again. The user's explicit energy adjustment or manual target takes precedence. The initial 20/30/50% energy split is an editable planning default, not a therapeutic or sport-specific prescription. Four-week weight trend is contextual evidence and does not silently alter the target. Fibre follows the selected reference or manual goal. These assumptions are displayed in settings.

The primary period average uses only days marked fully logged **and** items with a complete measured composition for that nutrient. Known partial contributions are separately labelled. Unknown is not zero, and zeros explicitly supplied by a source remain zeros. Net/available carbohydrates and USDA total/by-difference carbohydrates are never silently combined.
