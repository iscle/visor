package com.macedonga.visor.presentation.onboarding

import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.setup.BondFailed
import com.macedonga.visor.domain.model.setup.ProvisionFailure
import com.macedonga.visor.domain.model.setup.ProvisionStatus
import com.macedonga.visor.domain.model.setup.ProvisionStep

/** The Classic bond the linking page asks for first. */
sealed interface BondState {
    data object Idle : BondState
    data object Waiting : BondState
    data class Failed(val why: BondFailed.Why) : BondState
}

/** Where the linking page stands: the bond, then the change of owner. */
sealed interface LinkStep {
    data object Bonding : LinkStep
    data class Owning(val reached: List<ProvisionStep>) : LinkStep
    data class Ready(val target: GlassesTarget) : LinkStep
    data class NotBonded(val why: BondFailed.Why) : LinkStep
    data class NotOwned(val reached: List<ProvisionStep>, val cause: ProvisionFailure) : LinkStep

    val failed: Boolean get() = this is NotBonded || this is NotOwned

    companion object {
        /** An owned pair wins, then a failed bond; until the setup runs, the page still bonds. */
        fun of(bond: BondState, status: ProvisionStatus): LinkStep = when (status) {
            is ProvisionStatus.Done -> Ready(status.target)
            is ProvisionStatus.Failed -> if (bond is BondState.Failed) NotBonded(bond.why) else NotOwned(status.reached, status.cause)
            is ProvisionStatus.Running -> when (bond) {
                is BondState.Failed -> NotBonded(bond.why)
                BondState.Waiting -> Bonding
                BondState.Idle -> Owning(status.reached)
            }
            ProvisionStatus.Idle -> if (bond is BondState.Failed) NotBonded(bond.why) else Bonding
        }
    }
}
