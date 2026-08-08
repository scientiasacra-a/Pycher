# Keep kotlinx.serialization serializers + web3j's reflective generics.
# Signature is REQUIRED for web3j: its TypeReference reads its type parameter via getGenericSuperclass()
# (e.g. when decoding eth_call results) — without the Signature attribute, release/R8 builds crash with
# "Missing type parameter." EnclosingMethod keeps anonymous TypeReference subclasses resolvable.
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, SourceFile, LineNumberTable

# Keep our CLASS names (+ SourceFile/LineNumberTable above) so a crash trace shows the real class + line for the
# in-app crash logger. Deliberately CLASS-ONLY (no `{ *; }`): keeping all members as roots made R8 stop
# optimizing/inlining the whole app (dex +0.45 MB, Compose UI jank). Class-only lets R8 optimize method bodies
# again; an obfuscated method name in a trace can still be retraced via the build's mapping.txt if ever needed.
-keepnames class com.pycher.**
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class com.pycher.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- web3j / bouncycastle / jackson (Ethereum wallet) -----------------------
# Without these, R8 (release minify) strips reflection-loaded web3j/Jackson classes and the wallet
# breaks ONLY in the release build. Test the wallet on a RELEASE build, not just debug.
-keepclassmembers class org.web3j.protocol.** { *; }
-keepclassmembers class org.web3j.crypto.** { *; }
# Keep the JSON-RPC core layer WHOLE (classes + members, unoptimized). Jackson resolves each response's
# payload type from the GENERIC SIGNATURE chain (EthGetTransactionReceipt extends Response<TransactionReceipt>
# … up through org.web3j.protocol.core.Response<T>). R8 touching ANY class on that chain breaks the resolution
# and Jackson silently deserializes the result as a LinkedHashMap, which then throws "ClassCastException:
# LinkedHashMap cannot be cast to …TransactionReceipt" — in RELEASE builds only (this exact failure shipped in
# the NFT auto-forward: every receipt poll threw). Keeping only …methods.response.** was NOT enough because
# Response itself lives in org.web3j.protocol.core. Scoped to core.** (not protocol.**) so the unused IPC
# transport stays strippable — keeping it whole trips R8 on the deliberately-excluded jnr classes.
-keep class org.web3j.protocol.core.** { *; }
-keep class * extends org.web3j.abi.TypeReference
-keep class * extends org.web3j.abi.datatypes.Type
# Keep the whole ABI package un-optimized: web3j's makeTypeReference() builds anonymous TypeReference
# subclasses whose generic signature R8 would otherwise strip/inline (eth_call decoding -> "Missing type
# parameter"). Belt-and-braces with the Signature attribute above.
-keep class org.web3j.abi.** { *; }
-dontwarn org.bouncycastle.jce.provider.X509LDAPCertStoreSpi
-dontwarn org.bouncycastle.x509.util.LDAPStoreHelper
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn jnr.posix.**
-dontwarn java8.util.**
# Jackson — web3j (de)serializes JSON-RPC via reflection.
-keepnames class com.fasterxml.jackson.** { *; }
-keepclassmembers class * { @com.fasterxml.jackson.annotation.* <fields>; }
-dontwarn com.fasterxml.jackson.databind.**
