package mayday.adapters.postgres

import mayday.Ports
import mayday.adapters.memory.InProcessEventBus
import mayday.ports
import mayday.shared.ports.secondary.StoreContract

/** Uses MAYDAY_TEST_DATABASE_URL when set, else one disposable PostgreSQL container per test run. Each test gets its own schema. */
class PostgresStoreContractTest : StoreContract() {
    override fun newPorts(): Ports = PostgresStore(TestDatabase.instance.freshSchema()).ports(InProcessEventBus())
}
