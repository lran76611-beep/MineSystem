package com.minesystem.knowledge;

/**
 * Whether JEI has published its runtime yet, asked without naming a JEI type.
 *
 * <p>Two lines, and each is deliberate. The state itself lives on {@link JeiLayoutReader}, which is
 * the class JEI calls into and therefore only ever loaded by JEI. Reporting it through {@link
 * JeiRecipes} - the class that checks whether JEI is installed at all - means a caller can ask "is JEI
 * usable" without touching the reader, so a client without JEI never loads the class that names its
 * types. That is the same split as everywhere else in this integration, and it exists for the same
 * reason: the check must be cheap and total, and the reference must be unreachable.
 */
final class JeiRuntimeState {

    private JeiRuntimeState() {
    }

    /** True when the reader holds a runtime handle. */
    static boolean isReady() {
        return JeiLayoutReader.ready();
    }
}
