package acme.shop

import kotlin.system.exitProcess

/** `acme-shop` runs the shop (control page, metrics, traces, scenarios, Grafana setup); `acme-shop history` writes its past into Mayday. */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        null, "serve" -> {
            exitProcess(Simulator.main())
        }

        "history" -> {
            exitProcess(History.main())
        }

        else -> {
            System.err.println("usage: acme-shop [serve | history]")
            exitProcess(2)
        }
    }
}
