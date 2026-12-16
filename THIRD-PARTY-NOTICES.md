# Componentes de terceiros

Os termos do RelapseGuard em [LICENSE](LICENSE) abrangem os materiais próprios do projeto. Os componentes abaixo conservam suas licenças.

| Componente | Licença ou aviso |
|---|---|
| apksig (`com.android.tools.build:apksig`, AOSP) — embutido no APK para assinar placeholders no aparelho | [Apache 2.0](licenses/Apache-2.0.txt) |
| Gradle Wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`) | [Apache 2.0](licenses/Apache-2.0.txt). Os scripts e o JAR preservam os avisos originais. |

Dependências de build e teste (Kotlin, JUnit, `org.json` apenas em teste, Detekt) são resolvidas pelo Gradle e mantêm seus próprios termos; nenhuma é redistribuída neste repositório. Bibliotecas AndroidX/Compose e apksig são empacotadas no APK e mantêm suas licenças Apache 2.0.
