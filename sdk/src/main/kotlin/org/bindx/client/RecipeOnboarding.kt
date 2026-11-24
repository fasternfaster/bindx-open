package org.bindx.client

import android.content.Intent
import org.bindx.core.AiRecipe
import org.bindx.core.AiRecipeGroup
import org.bindx.core.RecipeResolution

/**
 * Canonical onboarding notification copy shown when BindX Service (`org.bindx.runtime`) is absent (AST-04.1).
 */
data class OnboardingCopy(
    val message: String,
    val continueLabel: String,
    val degradedLabel: String,
) {
    companion object {
        val DEFAULT = OnboardingCopy(
            message = "This app uses on-device intelligence and requires a one-time installation of a helper application. You will need to authorize this app and any others once and install the required intelligence package. Continue, or use the app without intelligence.",
            continueLabel = "Continue",
            degradedLabel = "Use Without Intelligence",
        )
    }
}

/**
 * Quiet-by-default result of [BindXClient.ensureReady] (AST-04.1).
 *
 * Apps inspect this state without interrupting the user unless they explicitly choose to
 * surface missing-service onboarding or degraded-state UX.
 */
sealed class EnsureReadyResult {
    data class Ready(val resolution: RecipeResolution) : EnsureReadyResult()

    data class Degraded(
        val resolution: RecipeResolution,
        val unmetGroups: List<AiRecipeGroup>,
    ) : EnsureReadyResult()

    data class ServiceMissing(
        val installIntent: Intent,
        val referrerQuery: String,
        val copy: OnboardingCopy = OnboardingCopy.DEFAULT,
    ) : EnsureReadyResult()
}
