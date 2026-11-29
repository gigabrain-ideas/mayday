package mayday.adapters.memory

import mayday.ports
import mayday.shared.ports.secondary.StoreContract

class MemoryStoreContractTest : StoreContract() {
    override fun newPorts() = MemoryStore(null).ports()
}
