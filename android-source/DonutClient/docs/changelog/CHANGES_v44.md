# v44 - build fix

- ExtraModules.kt: itemCount() used "return" inside a one-line function, which Kotlin rejects (CI error at line 120). Rewritten with a normal body. No behaviour change.
- Host.kt: property `official` and function `setOfficial(on)` produced the same JVM method (setOfficial(Z)V) and failed the app build. The function now has @JvmName("applyOfficial"); Kotlin callers are unchanged.
