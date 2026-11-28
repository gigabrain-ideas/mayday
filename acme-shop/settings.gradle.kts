rootProject.name = "acme-shop"

// Mayday is included for the tests only: HistoryContractTest reads the rows that the history writer put into PostgreSQL with
// Mayday's own store adapter, so a change of Mayday's row format fails this build. The application itself has no Mayday code.
includeBuild("..")
