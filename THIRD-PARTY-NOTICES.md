# Componentes de terceiros

Os termos do RelapseGuard em [LICENSE](LICENSE) abrangem os materiais próprios do projeto. Os componentes abaixo conservam suas licenças.

| Componente | Licença ou aviso |
|---|---|
| apksig (`com.android.tools.build:apksig`, AOSP) — embutido no APK para assinar placeholders no aparelho | [Apache 2.0](licenses/Apache-2.0.txt) |
| Eclipse Paho MQTT Java client (`org.eclipse.paho.client.mqttv3`) — embutido no APK (D05) | EPL 2.0 / EDL 1.0 (escolha do distribuidor: EDL 1.0, licença BSD-3) |
| MQTTnet — embutido em `rg-agent.exe` (E06) | MIT |
| .NET runtime e `Microsoft.Extensions.*`, `System.Security.Cryptography.ProtectedData` — embutidos em `rg-agent.exe` (self-contained) | MIT |
| Gradle Wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`) | [Apache 2.0](licenses/Apache-2.0.txt). Os scripts e o JAR preservam os avisos originais. |

Dependências de build e teste (Kotlin, JUnit, `org.json` apenas em teste, Detekt) são resolvidas pelo Gradle e mantêm seus próprios termos; nenhuma é redistribuída neste repositório. Bibliotecas AndroidX/Compose e apksig são empacotadas no APK e mantêm suas licenças Apache 2.0.

Coordenador (Python): `paho-mqtt` (EPL 2.0 / EDL 1.0) e `cryptography` (Apache 2.0 / BSD) são instalados no contêiner do add-on a partir dos repositórios de pacotes; não são redistribuídos neste repositório. Testes .NET usam xUnit e Microsoft.NET.Test.Sdk (Apache 2.0 / MIT), não redistribuídos.
