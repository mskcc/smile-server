---
applyTo: "service/src/test/**"
---

# Copilot Instructions for `service/src/test/`

Scope: unit and integration tests for the `service` module
(`service/src/test/java/org/mskcc/smile/service/`) and their fixtures
(`service/src/test/resources/`).

## Running tests

```bash
# All service tests
mvn test -pl service

# Single test class
mvn test -pl service -Dtest=RequestServiceTest

# Single test method
mvn test -pl service -Dtest=RequestServiceTest#testMethodName
```

Integration tests require Docker (TestContainers spins up a real `neo4j:5.19.0`
container per test class) — make sure Docker is running locally before executing
tests.

## Test types

- **Integration tests** (`RequestServiceTest`, `SampleServiceTest`, `PatientServiceTest`,
  `TempoServiceTest`, `CorrectCmoPatientIdHandlerTest`, `PatientIdMappingServiceTest`,
  `DbGapServiceTest`): boot a real Spring context (`SmileTestApp`) against a
  TestContainers-managed Neo4j instance. These make up most of the suite.
- **Plain unit tests** (`RequestDataFactoryUtilTest`, `SampleDataFactoryUtilTest`): no
  Spring context; test static factory/utility classes directly with JUnit 5 assertions.

## Integration test boilerplate

Every Neo4j-backed integration test class follows this shape — copy it rather than
inventing a new pattern:

```java
@SpringBootTest(
        classes = SmileTestApp.class,
        properties = {"spring.neo4j.authentication.username:neo4j", "databricks.url:"}
)
@Testcontainers
@Import(MockDataUtils.class)
public class SomeServiceTest {
    @Container
    private static final Neo4jContainer<?> databaseServer = new Neo4jContainer<>(
            DockerImageName.parse("neo4j:5.19.0"))
            .withEnv("NEO4J_dbms_security_procedures_unrestricted", "apoc.*,algo.*")
            .withPlugins("apoc");

    @DynamicPropertySource
    static void neo4jProperties(DynamicPropertyRegistry registry) {
        databaseServer.start();
        registry.add("spring.neo4j.authentication.password", databaseServer::getAdminPassword);
        registry.add("spring.neo4j.uri", databaseServer::getBoltUrl);
    }

    @TestConfiguration
    static class Config {
        @Bean
        public org.neo4j.ogm.config.Configuration configuration() { /* uri + credentials */ }

        @Bean
        public SessionFactory sessionFactory() {
            return new SessionFactory(configuration(), "org.mskcc.smile.persistence");
        }
    }
}
```

- `SmileTestApp` (`@SpringBootApplication` in this package) is the shared test Spring
  context. It registers real `*ServiceImpl` beans for request/sample/patient/tempo/
  cohort/dbGap services, but `@MockBean`s the NATS `Gateway`, `SSLUtils`,
  `DatabricksRepository`, `PatientIdMappingServiceImpl`, and all
  `*MessageHandlingServiceImpl` classes — tests exercise service logic directly rather
  than through NATS message handlers.
- Use `@BeforeEach` to call `session.purgeDatabase()` (via an autowired
  `SessionFactory`) and reseed only the mock requests/samples a given test class needs,
  loaded through `MockDataUtils`/`RequestDataFactory`. Don't rely on database state left
  over from another test class or method.
- Add `@TestMethodOrder(OrderAnnotation.class)` + `@Order(n)` only when a test class
  has genuine ordering dependencies between methods (see `RequestServiceTest`); prefer
  independent, order-agnostic tests otherwise.
- Inject Neo4j repositories (`SmileRequestRepository`, `SmileSampleRepository`,
  `SmilePatientRepository`, `TempoRepository`, `CohortCompleteRepository`) via a
  constructor when a test needs to assert directly against persisted graph state;
  inject services via field `@Autowired` for calling business logic under test.

## Mock data fixtures

- `MockDataUtils` (`@Component`, `@Import`ed per test class) is the single source of
  mock data. It parses tab-delimited manifest files at startup into
  `Map<String, MockJsonTestData>`:
  - `data/mocked_request_data_details.txt` → `mockedRequestJsonDataMap`
  - `data/dmp_clinical/mocked_dmp_data_details.txt` → `mockedDmpMetadataMap`
  - `data/tempo/mocked_tempo_data_details.txt` → `mockedTempoDataMap`
  - `data/dmp_clinical/mocked_dmp_patient_mappings.txt` → `mockedDmpPatientMapping`
  - Manifest columns are `identifier\tfilepath\tdescription`; `filepath` is resolved
    relative to `src/test/resources/data/`.
  - `EXPECTED_PATIENT_SAMPLES_COUNT` holds hardcoded expected sample counts per CMO
    patient ID for cross-checking after mutations (patient ID swaps, merges, etc.).
- When adding a new fixture JSON file, add a row to the relevant `*_data_details.txt`
  manifest with a descriptive `identifier` (tests look these up by name, e.g.
  `mockDataUtils.mockedRequestJsonDataMap.get("mockIncomingRequest1JsonDataWith2T2N")`)
  rather than hardcoding file paths in test classes.
- Build domain objects from fixture JSON via `RequestDataFactory.buildNewLimsRequestFromJson(...)`
  (or the equivalent `SampleDataFactory`/DMP metadata deserialization used by the target
  test) instead of hand-constructing `SmileRequest`/`SmileSample` graphs in tests.

## Conventions

- JUnit 5 (`org.junit.jupiter.api`) + `Assertions.assert*` — no AssertJ/Hamcrest.
- Keep test class Javadoc (`@author`, method-level `/** ... */`) consistent with
  existing files; every `@Test` method should have a short Javadoc describing intent.
- Follow Google Java Style / Checkstyle (110-char lines) — run `mvn checkstyle:checkstyle`
  from the repo root if unsure; CI will fail the build on violations.
- Don't add new test infrastructure (test runners, containers, mocking libraries)
  without a clear need — extend `MockDataUtils`/`SmileTestApp` instead of creating
  parallel setup.
