# Gson and kotlinx.serialization models: fields by name, and the constructors so Gson doesn't fall back to Unsafe.
# kotlinx.serialization ships its own rules; the Gson TypeToken and Signature rules come from Commons.
-keep class tomato.notes.models.* {
    <init>(...);
    <fields>;
}
