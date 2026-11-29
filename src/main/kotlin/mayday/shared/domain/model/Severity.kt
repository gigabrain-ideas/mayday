package mayday.shared.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class Severity(val rank: Int) {
    SEV1(1), SEV2(2), SEV3(3), SEV4(4), SEV5(5);

    fun atLeast(min: Severity) = rank <= min.rank
}
