# 使っているライブラリのライセンス

yybrowser simple 全体は GPL-3.0-or-later です（[LICENSE](LICENSE)）。広告ブロックの `yy-adblock` が GPL-3.0-or-later なので、これより緩いライセンスにはできません。アプリに入るほかのライブラリは、次のとおりそれぞれのライセンスのままで、どれも GPLv3 と組み合わせられます。

このリポジトリにライブラリのソースは入っていません（Gradle Wrapper を除く。Apache-2.0）。ビルドしたアプリを配るときは、GPL に従ってソースも手に入るようにし、各ライブラリの著作権表示とライセンスの全文も添えてください。

広告ブロックのリスト（EasyList など）は同梱していません。端末がそれぞれの配布元から取得し、配布元のライセンスに従います。

## Rust（`rust/Cargo.lock` の版。Android 向けのビルドで使うもの）

### MIT OR Apache-2.0

addr 0.15.6, aead 0.5.2, argon2 0.5.3, arrayvec 0.7.9, base64 0.23.1, base64ct 1.8.3, bitflags 2.13.2, blake2 0.10.6, block-buffer 0.10.4, cesu8 1.1.0, cfg-if 1.0.5, chacha20 0.9.1, chacha20poly1305 0.10.1, cipher 0.4.4, crypto-common 0.1.7, digest 0.10.7, displaydoc 0.2.7, either 1.19.0, getrandom 0.2.17, getrandom 0.3.4, idna 1.1.0, idna_adapter 1.2.2, inout 0.1.4, itertools 0.14.0, itoa 1.0.19, jni 0.21.1, jni-sys 0.3.1, jni-sys 0.4.1, jni-sys-macros 0.4.1, libc 0.2.192, log 0.4.35, opaque-debug 0.3.1, password-hash 0.5.0, percent-encoding 2.3.2, poly1305 0.8.0, ppv-lite86 0.2.21, proc-macro2 1.0.107, psl 2.1.282, psl-types 2.0.11, quote 1.0.47, rand 0.9.5, rand_chacha 0.9.0, rand_core 0.6.4, rand_core 0.9.5, regex 1.13.2, regex-automata 0.4.19, regex-syntax 0.8.12, rustc-hash 2.1.5, serde 1.0.230, serde_core 1.0.230, serde_derive 1.0.230, serde_json 1.0.157, smallvec 1.16.7, stable_deref_trait 1.2.1, syn 2.0.119, syn 3.0.10, thiserror 1.0.69, thiserror-impl 1.0.69, typenum 1.20.1, universal-hash 0.5.1, utf8_iter 1.1.0, utf_types 1.0.0, zeroize 1.9.2

### Unicode-3.0

icu_collections 2.4.0, icu_locale_core 2.4.0, icu_normalizer 2.4.0, icu_normalizer_data 2.4.0, icu_properties 2.4.0, icu_properties_data 2.4.0, icu_provider 2.4.0, litemap 0.8.3, potential_utf 0.1.6, tinystr 0.8.5, writeable 0.6.4, yoke 0.8.4, yoke-derive 0.8.4, zerofrom 0.1.8, zerofrom-derive 0.1.8, zerotrie 0.2.5, zerovec 0.11.9, zerovec-derive 0.11.7

### MIT

bytes 1.12.2, combine 4.6.10, generic-array 0.14.7, seahash 4.1.0, synstructure 0.14.0, zmij 1.0.23

### Unlicense OR MIT

aho-corasick 1.1.5, memchr 2.8.4

### (MIT OR Apache-2.0) AND Unicode-3.0

unicode-ident 1.0.27

### Apache-2.0

flatbuffers 25.12.19

### BSD-2-Clause OR Apache-2.0 OR MIT

zerocopy 0.8.66

### BSD-3-Clause

subtle 2.6.1

### GPL-3.0-or-later

yy-adblock 0.1.0

### MPL-2.0

adblock 0.13.11

`adblock` は MPL-2.0 です。ソースに「Incompatible With Secondary Licenses」の指定がないので、GPLv3 と組み合わせられます。ソース: <https://github.com/brave/adblock-rust>

## Android（Gradle）

すべて Apache-2.0 です。

- androidx.activity:activity-compose:1.13.0
- androidx.activity:activity-ktx:1.13.0
- androidx.activity:activity:1.13.0
- androidx.annotation:annotation-experimental:1.4.1
- androidx.annotation:annotation-jvm:1.9.1
- androidx.annotation:annotation:1.9.1
- androidx.arch.core:core-common:2.2.0
- androidx.arch.core:core-runtime:2.2.0
- androidx.autofill:autofill:1.0.0
- androidx.collection:collection-jvm:1.5.0
- androidx.collection:collection-ktx:1.5.0
- androidx.collection:collection:1.5.0
- androidx.compose.animation:animation-android:1.10.6
- androidx.compose.animation:animation-core-android:1.10.6
- androidx.compose.animation:animation-core:1.10.6
- androidx.compose.animation:animation:1.10.6
- androidx.compose.foundation:foundation-android:1.10.6
- androidx.compose.foundation:foundation-layout-android:1.10.6
- androidx.compose.foundation:foundation-layout:1.10.6
- androidx.compose.foundation:foundation:1.10.6
- androidx.compose.material3:material3-android:1.4.0
- androidx.compose.material3:material3:1.4.0
- androidx.compose.material:material-icons-core-android:1.7.8
- androidx.compose.material:material-icons-core:1.7.8
- androidx.compose.material:material-ripple-android:1.10.6
- androidx.compose.material:material-ripple:1.10.6
- androidx.compose.runtime:runtime-android:1.10.6
- androidx.compose.runtime:runtime-annotation-android:1.10.6
- androidx.compose.runtime:runtime-annotation:1.10.6
- androidx.compose.runtime:runtime-retain-android:1.10.6
- androidx.compose.runtime:runtime-retain:1.10.6
- androidx.compose.runtime:runtime-saveable-android:1.10.6
- androidx.compose.runtime:runtime-saveable:1.10.6
- androidx.compose.runtime:runtime:1.10.6
- androidx.compose.ui:ui-android:1.10.6
- androidx.compose.ui:ui-geometry-android:1.10.6
- androidx.compose.ui:ui-geometry:1.10.6
- androidx.compose.ui:ui-graphics-android:1.10.6
- androidx.compose.ui:ui-graphics:1.10.6
- androidx.compose.ui:ui-text-android:1.10.6
- androidx.compose.ui:ui-text:1.10.6
- androidx.compose.ui:ui-unit-android:1.10.6
- androidx.compose.ui:ui-unit:1.10.6
- androidx.compose.ui:ui-util-android:1.10.6
- androidx.compose.ui:ui-util:1.10.6
- androidx.compose.ui:ui:1.10.6
- androidx.compose:compose-bom:2026.03.01
- androidx.concurrent:concurrent-futures:1.1.0
- androidx.core:core-ktx:1.18.0
- androidx.core:core-viewtree:1.0.0
- androidx.core:core:1.18.0
- androidx.customview:customview-poolingcontainer:1.0.0
- androidx.documentfile:documentfile:1.0.0
- androidx.dynamicanimation:dynamicanimation:1.0.0
- androidx.emoji2:emoji2:1.4.0
- androidx.graphics:graphics-path:1.0.1
- androidx.interpolator:interpolator:1.0.0
- androidx.legacy:legacy-support-core-utils:1.0.0
- androidx.lifecycle:lifecycle-common-java8:2.10.0
- androidx.lifecycle:lifecycle-common-jvm:2.10.0
- androidx.lifecycle:lifecycle-common:2.10.0
- androidx.lifecycle:lifecycle-livedata-core-ktx:2.10.0
- androidx.lifecycle:lifecycle-livedata-core:2.10.0
- androidx.lifecycle:lifecycle-livedata:2.10.0
- androidx.lifecycle:lifecycle-process:2.10.0
- androidx.lifecycle:lifecycle-runtime-android:2.10.0
- androidx.lifecycle:lifecycle-runtime-compose-android:2.10.0
- androidx.lifecycle:lifecycle-runtime-compose:2.10.0
- androidx.lifecycle:lifecycle-runtime-ktx-android:2.10.0
- androidx.lifecycle:lifecycle-runtime-ktx:2.10.0
- androidx.lifecycle:lifecycle-runtime:2.10.0
- androidx.lifecycle:lifecycle-viewmodel-android:2.10.0
- androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0
- androidx.lifecycle:lifecycle-viewmodel-savedstate-android:2.10.0
- androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0
- androidx.lifecycle:lifecycle-viewmodel:2.10.0
- androidx.loader:loader:1.0.0
- androidx.localbroadcastmanager:localbroadcastmanager:1.0.0
- androidx.navigationevent:navigationevent-android:1.0.0
- androidx.navigationevent:navigationevent-compose-android:1.0.0
- androidx.navigationevent:navigationevent-compose:1.0.0
- androidx.navigationevent:navigationevent:1.0.0
- androidx.print:print:1.0.0
- androidx.profileinstaller:profileinstaller:1.4.0
- androidx.savedstate:savedstate-android:1.4.0
- androidx.savedstate:savedstate-compose-android:1.4.0
- androidx.savedstate:savedstate-compose:1.4.0
- androidx.savedstate:savedstate-ktx:1.4.0
- androidx.savedstate:savedstate:1.4.0
- androidx.startup:startup-runtime:1.1.1
- androidx.tracing:tracing:1.2.0
- androidx.transition:transition:1.6.0
- androidx.versionedparcelable:versionedparcelable:1.1.1
- androidx.webkit:webkit:1.15.0
- androidx.window:window-core-android:1.5.0
- androidx.window:window-core:1.5.0
- androidx.window:window:1.5.0
- com.google.guava:listenablefuture:1.0
- org.jetbrains.kotlin:kotlin-stdlib-common:2.2.10
- org.jetbrains.kotlin:kotlin-stdlib:2.2.10
- org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0
- org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.9.0
- org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0
- org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0
- org.jetbrains.kotlinx:kotlinx-serialization-bom:1.9.0
- org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0
- org.jetbrains.kotlinx:kotlinx-serialization-core:1.9.0
- org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.9.0
- org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0
- org.jetbrains:annotations:23.0.0
- org.jspecify:jspecify:1.0.0
