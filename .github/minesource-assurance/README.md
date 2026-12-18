# MineSource Assurance Kit (vendored)

Fuente: Mine-Source/MineSource-Universe @ ce147d8b78d19b781103703bee614aa53904bde0

Copia revisada del motor universal de QA. Para actualizarla, exporta el kit desde MineSource-Universe y revisa el diff completo.

- runner/: motor, adaptadores y autopruebas.
- schemas/: contratos de manifiesto e informes.
- templates/: manifiesto base y workflow invocador.
- docs/: límites y cobertura real.
- scripts/: exportador del kit.
- .github/workflows/: workflows incluidos para validar la copia.

La validación del kit comprueba autopruebas, puente Bukkit y escenarios SQLite aislados. No certifica automáticamente el plugin.
