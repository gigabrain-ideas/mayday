package mayday.shared.infrastructure.testcontainers

/** Renders the chart in deploy/helm. CI pulls this image before the tests. */
object Helm {
    const val IMAGE = "alpine/helm:4.3.3"
}
