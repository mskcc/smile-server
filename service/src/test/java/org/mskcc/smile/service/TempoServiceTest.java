package org.mskcc.smile.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mskcc.smile.model.SmileRequest;
import org.mskcc.smile.model.SmileSample;
import org.mskcc.smile.model.tempo.BamComplete;
import org.mskcc.smile.model.tempo.Cohort;
import org.mskcc.smile.model.tempo.CohortComplete;
import org.mskcc.smile.model.tempo.CohortValidationStatus;
import org.mskcc.smile.model.tempo.MafComplete;
import org.mskcc.smile.model.tempo.QcComplete;
import org.mskcc.smile.model.tempo.Tempo;
import org.mskcc.smile.model.tempo.json.CohortCompleteJson;
import org.mskcc.smile.persistence.neo4j.CohortRepository;
import org.mskcc.smile.persistence.neo4j.SmilePatientRepository;
import org.mskcc.smile.persistence.neo4j.SmileRequestRepository;
import org.mskcc.smile.persistence.neo4j.SmileSampleRepository;
import org.mskcc.smile.persistence.neo4j.TempoRepository;
import org.mskcc.smile.service.util.RequestDataFactory;
import org.neo4j.ogm.session.Session;
import org.neo4j.ogm.session.SessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Neo4jContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 *
 * @author ochoaa
 */
@SpringBootTest(
        classes = SmileTestApp.class,
        properties = {"spring.neo4j.authentication.username:neo4j", "databricks.url:"}
)
@Testcontainers
@Import(MockDataUtils.class)
public class TempoServiceTest {
    private ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private MockDataUtils mockDataUtils;

    @Autowired
    private SmileRequestService requestService;

    @Autowired
    private SmileSampleService sampleService;

    @Autowired
    private SmilePatientService patientService;

    @Autowired
    private TempoService tempoService;

    @Autowired
    private CohortService cohortService;

    // required for all test classes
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
        public org.neo4j.ogm.config.Configuration configuration() {
            return new org.neo4j.ogm.config.Configuration.Builder()
                    .uri(databaseServer.getBoltUrl())
                    .credentials("neo4j", databaseServer.getAdminPassword())
                    .build();
        }

        @Bean
        public SessionFactory sessionFactory() {
            // with domain entity base package(s)
            return new SessionFactory(configuration(), "org.mskcc.smile.persistence");
        }
    }

    @Autowired
    private SessionFactory sessionFactory;

    private final SmileRequestRepository requestRepository;
    private final SmileSampleRepository sampleRepository;
    private final SmilePatientRepository patientRepository;
    private final TempoRepository tempoRepository;
    private final CohortRepository cohortRepository;


    /**
     * Initializes the Neo4j repositories.
     * @param requestRepository
     * @param sampleRepository
     * @param patientRepository
     * @param tempoRepository
     * @param cohortRepository
     */
    @Autowired
    public TempoServiceTest(SmileRequestRepository requestRepository,
            SmileSampleRepository sampleRepository, SmilePatientRepository patientRepository,
            TempoRepository tempoRepository, CohortRepository cohortRepository) {
        this.requestRepository = requestRepository;
        this.sampleRepository = sampleRepository;
        this.patientRepository = patientRepository;
        this.tempoRepository = tempoRepository;
        this.cohortRepository = cohortRepository;
    }

    /**
     * Persists the Mock Request data to the test database.
     * @throws Exception
     */
    @BeforeEach
    public void initializeMockDatabase() throws Exception {
        Session session = sessionFactory.openSession();
        session.purgeDatabase();

        // mock request id: MOCKREQUEST1_B
        MockJsonTestData request1Data = mockDataUtils.mockedRequestJsonDataMap
                .get("mockIncomingRequest1JsonDataWith2T2N");
        SmileRequest request1 =
                RequestDataFactory.buildNewLimsRequestFromJson(request1Data.getJsonString());
        requestService.saveRequest(request1);

        // mock request id: 22022_BZ
        MockJsonTestData request2Data = mockDataUtils.mockedRequestJsonDataMap
                .get("mockIncomingRequest2bJsonDataMissing1N");
        SmileRequest request2 =
                RequestDataFactory.buildNewLimsRequestFromJson(request2Data.getJsonString());
        requestService.saveRequest(request2);

        // mock request id: 33344_Z
        MockJsonTestData request3Data = mockDataUtils.mockedRequestJsonDataMap
                .get("mockIncomingRequest3JsonDataPooledNormals");
        SmileRequest request3 =
                RequestDataFactory.buildNewLimsRequestFromJson(request3Data.getJsonString());
        requestService.saveRequest(request3);

        // mock request id: 145145_IM
        MockJsonTestData request5Data = mockDataUtils.mockedRequestJsonDataMap
                .get("mockIncomingRequest5JsonPtMultiSamples");
        SmileRequest request5 =
                RequestDataFactory.buildNewLimsRequestFromJson(request5Data.getJsonString());
        requestService.saveRequest(request5);
    }

    @Test
    public void testBamCompleteEventSave() throws Exception {
        Tempo tempo1 = new Tempo();
        tempo1.addBamCompleteEvent(getBamCompleteEventData("mockBamCompleteSampleB1"));

        // get sample from db
        String requestId = "MOCKREQUEST1_B";
        String igoId = "MOCKREQUEST1_B_1";
        SmileSample sample1 = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);
        tempo1.setSmileSample(sample1); // this should link the tempo node to the correct sample node
        tempoService.saveTempoData(tempo1);

        // confirm can be fetched in this direction (tempo node to sample)
        Tempo tempoAfterSave = tempoService.getTempoDataBySampleId(sample1);
        Assertions.assertNotNull(tempoAfterSave);

        // confirm can get to tempo data from the sample node as well
        SmileSample sample1Updated = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);
        Tempo sampleTempoUpdated = sample1Updated.getTempo();
        Assertions.assertNotNull(sampleTempoUpdated);
    }

    @Test
    public void testTempoMultipleBamCompleteEvents() throws Exception {
        Tempo tempo3 = new Tempo();
        // this bam complete has a FAIL status
        tempo3.addBamCompleteEvent(getBamCompleteEventData("mockBamCompleteSampleB3"));

        String requestId = "MOCKREQUEST1_B";
        String igoId = "MOCKREQUEST1_B_3";
        SmileSample sample3 = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);
        tempo3.setSmileSample(sample3); // this should link the tempo node to the correct sample node
        tempoService.saveTempoData(tempo3);

        // confirm can be fetched in this direction (tempo node to sample)
        Tempo tempoAfterSave = tempoService.getTempoDataBySampleId(sample3);
        Assertions.assertNotNull(tempoAfterSave);
        Assertions.assertEquals(1, tempoAfterSave.getBamCompleteEvents().size());

        // mock a new bam complete event for sample, this time with status PASS
        tempoAfterSave.addBamCompleteEvent(getBamCompleteEventData("mockBamCompleteSampleB3pass"));
        tempoService.saveTempoData(tempoAfterSave); // persist new bam complete event

        // fetch updated tempo data for sample - there should be two
        // bam complete events after the second update
        Tempo tempoAfterSaveAgain = tempoService.getTempoDataBySampleId(sample3);
        Assertions.assertEquals(2, tempoAfterSaveAgain.getBamCompleteEvents().size());
    }

    @Test
    public void testMafCompleteEventSave() throws Exception {
        String igoId = "MOCKREQUEST1_B_1";
        MafComplete mafCompleteB1 = getMafCompleteEventData("mockMafCompleteSampleB1");
        tempoService.mergeMafCompleteEventBySamplePrimaryId(igoId, mafCompleteB1);
        // confirming that the query does return the correct amount of specific events
        // and distinguishes them from other event types
        Tempo tempoAfterSave = tempoService.getTempoDataBySamplePrimaryId(igoId);
        Assertions.assertEquals(1, tempoAfterSave.getMafCompleteEvents().size());
        Assertions.assertTrue(!tempoAfterSave.getCustodianInformation().isBlank());
        Assertions.assertTrue(!tempoAfterSave.getAccessLevel().isBlank());
    }

    @Test
    public void testQcCompleteEventSave() throws Exception {
        String igoId = "MOCKREQUEST1_B_1";
        QcComplete qcComplete1 = getQcCompleteEventData("mockQcCompleteSampleB1");
        tempoService.mergeQcCompleteEventBySamplePrimaryId(igoId, qcComplete1);
        // confirming that the query does return the correct amount of specific events
        // and distinguishes them from other event types
        Tempo tempoAfterSave = tempoService.getTempoDataBySamplePrimaryId(igoId);
        Assertions.assertEquals(1, tempoAfterSave.getQcCompleteEvents().size());
        Assertions.assertTrue(!tempoAfterSave.getCustodianInformation().isBlank());
        Assertions.assertTrue(!tempoAfterSave.getAccessLevel().isBlank());
    }

    @Test
    public void testCohortCompleteEventSave() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        // cohort should have 4 samples linked to it
        Cohort cohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(4, cohort.getCohortSamples().size());

        // confirm we can get number of cohorts for a sample by primary id
        List<Cohort> cohortsBySample =
                cohortService.getCohortsBySamplePrimaryId("MOCKREQUEST1_B_1");
        Assertions.assertEquals(1, cohortsBySample.size());

        // save a new cohort with the same sample as above
        CohortCompleteJson ccJson2 = getCohortEventData("mockCohortCompleteCCSPPPQQQQ2");
        cohortService.saveCohort(new Cohort(ccJson2), ccJson2.getTumorNormalPairsAsSet());

        // sample should now have 2 cohorts linked to it
        List<Cohort> cohortsBySampleUpdated =
                cohortService.getCohortsBySamplePrimaryId("MOCKREQUEST1_B_1");
        Assertions.assertEquals(2, cohortsBySampleUpdated.size());
    }

    @Test
    public void testUpdateCohortCompleteData() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        Cohort cohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");

        CohortCompleteJson ccJsonUpdate = getCohortEventData("mockCohortCompleteCCSPPPQQQQUpdated");

        Cohort updatedCohort = new Cohort(ccJsonUpdate);
        Boolean hasUpdates = cohortService.hasUpdates(cohort, updatedCohort);
        Assertions.assertTrue(hasUpdates);
    }

    /**
     * Mocks the checks that happen when determining if a valid update has arrived for an existing cohort.
     * @throws Exception
     */
    @Test
    public void testUpdateProvisionalCohortToDelivered() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        ccJson.setStatus("PROVISIONAL");
        Cohort provisionalCohort = new Cohort(ccJson);
        cohortService.saveCohort(provisionalCohort, ccJson.getTumorNormalPairsAsSet());
        Cohort savedCohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals("PROVISIONAL", savedCohort.getLatestCohortComplete().getStatus());

        CohortCompleteJson ccJsonUpdate = getCohortEventData("mockCohortCompleteCCSPPPQQQQUpdated");
        Cohort updatedCohort = new Cohort(ccJsonUpdate);

        Boolean hasUpdates = cohortService.hasUpdates(savedCohort, updatedCohort);
        Assertions.assertTrue(hasUpdates);
        savedCohort.addCohortComplete(updatedCohort.getLatestCohortComplete());
        cohortService.saveCohort(savedCohort, updatedCohort.getCohortSamplePrimaryIds());
        Cohort cohortAfterUpdate = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals("PASS", cohortAfterUpdate.getLatestCohortComplete().getStatus());
    }

    /**
     * Confirms that a cohort's validation status can be persisted and retrieved,
     * and that a subsequent update to the validation status overwrites the previous one.
     * @throws Exception
     */
    @Test
    public void testUpdateCohortValidationStatus() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        Cohort cohort = new Cohort(ccJson);
        cohortService.saveCohort(cohort, ccJson.getTumorNormalPairsAsSet());
        Cohort savedCohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        // no validation status persisted yet
        Assertions.assertNull(savedCohort.getValidationStatus());

        CohortValidationStatus validationStatus = new CohortValidationStatus();
        validationStatus.setJsonSchemaValidated(Boolean.TRUE);
        validationStatus.setPassesAllChecks(Boolean.FALSE);
        validationStatus.setInvalidEndUsers(Arrays.asList("enduser1"));
        validationStatus.setInvalidPmUsers(Arrays.asList("pmuser1"));
        savedCohort.setValidationStatus(validationStatus);

        Boolean updated = cohortService.updateCohortValidationStatus(savedCohort);
        Assertions.assertTrue(updated);

        Cohort cohortAfterUpdate = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertNotNull(cohortAfterUpdate.getValidationStatus());
        Assertions.assertEquals(Boolean.TRUE,
                cohortAfterUpdate.getValidationStatus().getJsonSchemaValidated());
        Assertions.assertEquals(Boolean.FALSE,
                cohortAfterUpdate.getValidationStatus().getPassesAllChecks());
        Assertions.assertEquals(Arrays.asList("enduser1"),
                cohortAfterUpdate.getValidationStatus().getInvalidEndUsers());

        // persisting a new validation status should overwrite the previous one, not duplicate it
        CohortValidationStatus updatedValidationStatus = new CohortValidationStatus();
        updatedValidationStatus.setJsonSchemaValidated(Boolean.TRUE);
        updatedValidationStatus.setPassesAllChecks(Boolean.TRUE);
        cohortAfterUpdate.setValidationStatus(updatedValidationStatus);
        Boolean updatedAgain = cohortService.updateCohortValidationStatus(cohortAfterUpdate);
        Assertions.assertTrue(updatedAgain);

        Cohort cohortAfterSecondUpdate = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(Boolean.TRUE,
                cohortAfterSecondUpdate.getValidationStatus().getPassesAllChecks());
    }

    @Test
    public void testPopulatingTempoDataNoInitialRunDate() throws Exception {
        // using a tumor sample to trigger population of tempo data
        String igoId = "MOCKREQUEST1_B_3";
        String requestId = "MOCKREQUEST1_B";
        SmileSample sample = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);

        Tempo tempo = new Tempo();
        tempo.setSmileSample(sample);
        Tempo savedTempo = tempoService.saveTempoData(tempo);

        Assertions.assertEquals("MSK Embargo", savedTempo.getAccessLevel());
        Assertions.assertEquals(null, savedTempo.getInitialPipelineRunDate());
        Assertions.assertEquals(null, savedTempo.getEmbargoDate());
    }

    @Test
    public void testPopulatingTempoDataWithInitialRunDate() throws Exception {
        // using a tumor sample to trigger population of tempo data
        String igoId = "MOCKREQUEST1_B_1";
        String requestId = "MOCKREQUEST1_B";
        SmileSample sample = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);

        // save a cohort complete event to establish an initial pipeline run date
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());

        Tempo tempo = new Tempo();
        tempo.setSmileSample(sample);
        Tempo savedTempo = tempoService.saveTempoData(tempo);

        // assert data persisted correctly
        Assertions.assertEquals("Foo Bar", savedTempo.getCustodianInformation());
        Assertions.assertEquals("2022-11-12", savedTempo.getInitialPipelineRunDate());
        Assertions.assertEquals("MSK Public", savedTempo.getAccessLevel());
        // assert that embargo date is set to 18 months after initial pipeline run date
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE;
        LocalDate initialPipelineRunDate = LocalDate.parse(savedTempo.getInitialPipelineRunDate(), formatter);
        LocalDate embargoDate = LocalDate.parse(savedTempo.getEmbargoDate(), formatter);
        Assertions.assertEquals(initialPipelineRunDate.plusMonths(18), embargoDate);
    }

    @Test
    public void testNormalSampleTumorSampleTempoImportDefaults() throws Exception {
        String requestId = "MOCKREQUEST1_B";

        // sample MOCKREQUEST1_B_2 is "Normal" which should not have default values set to
        // tempo.custodianInformation or tempo.accessLevel
        String igoId2 = "MOCKREQUEST1_B_2";
        Tempo tempo2 = new Tempo();
        tempo2.addBamCompleteEvent(getBamCompleteEventData("mockBamCompleteSampleB2"));
        SmileSample sample2 = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId2);
        tempo2.setSmileSample(sample2); // this should link the tempo node to the correct sample node
        tempoService.saveTempoData(tempo2);

        // assert data persisted correctly
        Tempo tempoAfterSave2 = tempoService.getTempoDataBySamplePrimaryId(igoId2);
        Assertions.assertTrue(StringUtils.isBlank(tempoAfterSave2.getCustodianInformation()));
        Assertions.assertTrue(StringUtils.isBlank(tempoAfterSave2.getAccessLevel()));

        // sample MOCKREQUEST1_B_3 is "Tumor" which should have default values set to
        // tempo.custodianInformation and tempo.accessLevel
        String igoId3 = "MOCKREQUEST1_B_3";
        Tempo tempo3 = new Tempo();
        tempo3.addBamCompleteEvent(getBamCompleteEventData("mockBamCompleteSampleB3"));
        SmileSample sample3 = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId3);
        tempo3.setSmileSample(sample3); // this should link the tempo node to the correct sample node
        tempoService.saveTempoData(tempo3);

        // assert data persisted correctly
        Tempo tempoAfterSave3 = tempoService.getTempoDataBySamplePrimaryId(igoId3);
        Assertions.assertTrue(!tempoAfterSave3.getCustodianInformation().isBlank());
        Assertions.assertTrue(!tempoAfterSave3.getAccessLevel().isBlank());
    }

    /**
     * Tests updates (appending) cohort sample list.
     * @throws Exception
     */
    @Test
    public void testCohortSampleListUpdate() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        Cohort cohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(4, cohort.getCohortSamplePrimaryIds().size());

        CohortCompleteJson ccJsonUpdate =
                getCohortEventData("mockCohortCompleteCCSPPPQQQQUpdatedSamplesOnly");
        Assertions.assertEquals(6, ccJsonUpdate.getTumorNormalPairsAsSet().size());

        Cohort updatedCohort = new Cohort(ccJsonUpdate);
        Boolean hasUpdates = cohortService.hasUpdates(cohort, updatedCohort);
        Assertions.assertTrue(hasUpdates);

        // verify there are 2 new samples getting added to the cohort
        Set<String> newSamples = ccJsonUpdate.getTumorNormalPairsAsSet();
        newSamples.removeAll(cohort.getCohortSamplePrimaryIds());
        Assertions.assertEquals(2, newSamples.size());

        // save cohort and verify that it now has 6 samples instead of 4
        cohortService.saveCohort(cohort, newSamples);
        Cohort cohortAfterSave = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(6, cohortAfterSave.getCohortSamplePrimaryIds().size());
    }

    /**
     * Tests replacement of cohort sample list (mocks intake of cohort update) - first all existing
     * cohort-sample relationships are detached before re-adding the incoming sample list - fully replacing
     * the cohort's sample list rather than appending to it only if there are differences to capture.
     * @throws Exception
     */
    @Test
    public void testUpdateCohortSamplesListReplacesExistingSamples() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        Cohort cohort = new Cohort(ccJson);
        cohortService.saveCohort(cohort, ccJson.getTumorNormalPairsAsSet());
        Cohort savedCohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(4, savedCohort.getCohortSamplePrimaryIds().size());

        // replace the cohort's sample list with a smaller, non-overlapping-count subset
        Set<String> replacementSampleIds = Set.of("MOCKREQUEST1_B_1", "MOCKREQUEST1_B_3");
        Boolean updated = cohortService.updateCohortSamplesList(savedCohort, replacementSampleIds);
        Assertions.assertTrue(updated);

        // verify the cohort's sample list was fully replaced (detached + re-added)
        // rather than merged with the previously persisted 4 samples
        Cohort cohortAfterUpdate = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals(2, cohortAfterUpdate.getCohortSamplePrimaryIds().size());
        Assertions.assertTrue(
                cohortAfterUpdate.getCohortSamplePrimaryIds().containsAll(replacementSampleIds));
    }

    @Test
    public void testFindSamplesNoLongerEmbargoed() throws Exception {
        // using a tumor sample to trigger population of tempo data
        String igoId = "MOCKREQUEST1_B_3";
        String requestId = "MOCKREQUEST1_B";
        SmileSample sample = sampleService.getResearchSampleByRequestAndIgoId(requestId, igoId);

        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());

        Tempo tempo = new Tempo();
        tempo.setSmileSample(sample);
        // calling this will populate the sample's tempo node initial run date and embargo date values
        tempoService.saveTempoData(tempo);
        // manually set access level to MSK Embargo for this test
        tempoService.updateTempoAccessLevel(Arrays.asList(igoId), "MSK Embargo");

        List<UUID> tempoIds = tempoService.getTempoIdsNoLongerEmbargoed();
        Assertions.assertEquals(1, tempoIds.size());
    }

    @Test
    public void testInitAndSaveDefaultTempoDataWithFallbackToCohortDate() throws Exception {
        // use a tumor sample that doet not belong to an existing cohort
        String igoId = "MOCKREQUEST1_B_3";
        Tempo preTempo = tempoService.getTempoDataBySamplePrimaryId(igoId);
        Assertions.assertNull(preTempo);

        // save a new tempo for this sample and assert tempo dates are null
        SmileSample sample = sampleService.getSampleByInputId(igoId);
        Tempo newTempo = new Tempo(sample);
        Tempo savedPreTempo = tempoService.saveTempoData(newTempo);
        Assertions.assertNull(savedPreTempo.getInitialPipelineRunDate());
        Assertions.assertNull(savedPreTempo.getEmbargoDate());

        // call initAndSaveDefaultTempoData with a fallback date
        String fallbackCohortDate = "2024-06-01 12:00";
        Tempo tempo = tempoService.initAndSaveDefaultTempoData(igoId, fallbackCohortDate);

        // verify that the tempo dates are set based on the fallback date
        Assertions.assertEquals("2024-06-01", tempo.getInitialPipelineRunDate());
        Assertions.assertEquals("2025-12-01", tempo.getEmbargoDate());
    }

    @Test
    public void testInitAndSaveBatchTempoDataWithFallbackToCohortDate() throws Exception {
        // use a tumor sample that doet not belong to an existing cohort
        String igoId = "MOCKREQUEST1_B_3";
        Tempo preTempo = tempoService.getTempoDataBySamplePrimaryId(igoId);
        Assertions.assertNull(preTempo);

        // call batch create tempo nodes for current sample
        SmileSample sample = sampleService.getSampleByInputId(igoId);
        String fallbackCohortDate = "2024-06-01 12:00";
        Integer actual =
                tempoService.batchCreateTempoNodesForSamplePrimaryIds(
                        Arrays.asList("MOCKREQUEST1_B_3"), fallbackCohortDate);
        Assertions.assertEquals(1, actual);
        Tempo tempo = tempoService.getTempoDataBySampleId(sample);
        // verify that the tempo dates are set based on the fallback date
        Assertions.assertEquals("2024-06-01", tempo.getInitialPipelineRunDate());
        Assertions.assertEquals("2025-12-01", tempo.getEmbargoDate());
    }

    /**
     * Provisional cohorts do not have a delivery date, so samples that only belong to a provisional
     * cohort should not have an initial pipeline run date until that cohort is delivered. The sample
     * list does not change on delivery, which mocks the "no new samples" path of the message handler.
     * @throws Exception
     */
    @Test
    public void testPromotedCohortSetsInitRunDateForExistingSamples() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        saveProvisionalCohort(ccJson);
        Tempo tempoBefore = tempoService.getTempoDataBySamplePrimaryId("MOCKREQUEST1_B_1");
        Assertions.assertTrue(StringUtils.isBlank(tempoBefore.getInitialPipelineRunDate()));
        Assertions.assertTrue(StringUtils.isBlank(tempoBefore.getEmbargoDate()));
        Assertions.assertEquals("MSK Embargo", tempoBefore.getAccessLevel());

        // only the status and date differ between the provisional and the delivered events
        ccJson.setStatus("DELIVERED");
        ccJson.setDate("2024-06-01 12:00");
        Cohort deliveredCohort = new Cohort(ccJson);
        Cohort savedCohort = cohortService.getCohortByCohortId(ccJson.getCohortId());
        Assertions.assertTrue(cohortService.hasCohortCompleteUpdates(savedCohort, deliveredCohort));
        savedCohort.addCohortComplete(deliveredCohort.getLatestCohortComplete());
        cohortService.saveCohort(savedCohort, new HashSet<>());

        for (String primaryId : ccJson.getTumorNormalPairsAsSet()) {
            assertTempoDates(primaryId, "2024-06-01", "2025-12-01");
        }
        Assertions.assertEquals("MSK Public",
                tempoService.getTempoDataBySamplePrimaryId("MOCKREQUEST1_B_1").getAccessLevel());
    }

    /**
     * Cohorts can also be promoted by the cohort update handler, which only saves the cohort complete
     * event. The date falls back on the day of the promotion if the event does not provide one.
     * @throws Exception
     */
    @Test
    public void testPromotedCohortWithoutDeliveryDate() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        Cohort savedCohort = saveProvisionalCohort(ccJson);
        ccJson.setStatus("DELIVERED");
        savedCohort.addCohortComplete(new CohortComplete(ccJson));
        cohortService.saveCohortComplete(savedCohort);

        LocalDate today = LocalDate.now();
        assertTempoDates("MOCKREQUEST1_B_1", today.toString(), today.plusMonths(18).toString());
    }

    /**
     * Promoting a cohort must not replace an initial pipeline run date with a later one.
     * @throws Exception
     */
    @Test
    public void testPromotedCohortDoesNotOverrideEarlierInitRunDate() throws Exception {
        // samples MOCKREQUEST1_B_1 and MOCKREQUEST1_B_2 are first delivered on 2022-11-12
        CohortCompleteJson ccJson2 = getCohortEventData("mockCohortCompleteCCSPPPQQQQ2");
        cohortService.saveCohort(new Cohort(ccJson2), ccJson2.getTumorNormalPairsAsSet());

        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        Cohort savedCohort = saveProvisionalCohort(ccJson);
        ccJson.setStatus("DELIVERED");
        ccJson.setDate("2024-06-01 12:00");
        savedCohort.addCohortComplete(new CohortComplete(ccJson));
        cohortService.saveCohortComplete(savedCohort);

        assertTempoDates("MOCKREQUEST1_B_1", "2022-11-12", "2024-05-12");
        assertTempoDates("MOCKREQUEST1_B_3", "2024-06-01", "2025-12-01");
    }

    /**
     * Recalculating the dates must not clear an access level that does not need to change.
     * @throws Exception
     */
    @Test
    public void testRecalculatingInitRunDatePreservesAccessLevel() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        ccJson.setDate(LocalDate.now() + " 12:00");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        String publishedAccessLevel = "Published (PMID 12345678)";
        tempoService.updateTempoAccessLevel(Arrays.asList("MOCKREQUEST1_B_3"), publishedAccessLevel);

        // saving the cohort again recalculates the dates and access level for its samples
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        Assertions.assertEquals("MSK Embargo",
                tempoService.getTempoDataBySamplePrimaryId("MOCKREQUEST1_B_1").getAccessLevel());
        Assertions.assertEquals(publishedAccessLevel,
                tempoService.getTempoDataBySamplePrimaryId("MOCKREQUEST1_B_3").getAccessLevel());
    }

    /**
     * An existing initial pipeline run date must survive a cohort complete event with an empty date.
     * @throws Exception
     */
    @Test
    public void testEmptyCohortDateDoesNotClearInitRunDate() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());

        CohortCompleteJson ccJson2 = getCohortEventData("mockCohortCompleteCCSPPPQQQQ2");
        ccJson2.setDate("");
        cohortService.saveCohort(new Cohort(ccJson2), ccJson2.getTumorNormalPairsAsSet());
        assertTempoDates("MOCKREQUEST1_B_1", "2022-11-12", "2024-05-12");
    }

    /**
     * Samples added to MSKWESRP that do not belong to another cohort use the date they were added
     * instead of the MSKWESRP delivery date. All other samples keep their earlier date.
     * @throws Exception
     */
    @Test
    public void testSamplesAddedToMskWesRpInitRunDate() throws Exception {
        // samples MOCKREQUEST1_B_1 and MOCKREQUEST1_B_2 already belong to another cohort
        CohortCompleteJson ccJson2 = getCohortEventData("mockCohortCompleteCCSPPPQQQQ2");
        cohortService.saveCohort(new Cohort(ccJson2), ccJson2.getTumorNormalPairsAsSet());

        // MSKWESRP was first delivered long before these samples are added
        CohortCompleteJson mskWesRpJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        mskWesRpJson.setCohortId("MSKWESRP");
        mskWesRpJson.setDate("2020-01-01 12:00");
        Cohort mskWesRp = new Cohort(mskWesRpJson);
        cohortService.saveCohort(mskWesRp, Set.of("MOCKREQUEST1_B_4"));
        // mock a sample that was added to MSKWESRP some time ago
        sessionFactory.openSession().query("MATCH (t:Tempo)<-[:HAS_TEMPO]-(:Sample)-[:HAS_METADATA]->"
                + "(:SampleMetadata {primaryId: 'MOCKREQUEST1_B_4'}) "
                + "SET t.initialPipelineRunDate = '2025-01-15', t.embargoDate = '2026-07-15'",
                new HashMap<>());

        // the update handler replaces the full sample list
        Assertions.assertTrue(cohortService.updateCohortSamplesList(mskWesRp,
                mskWesRpJson.getTumorNormalPairsAsSet()));

        LocalDate today = LocalDate.now();
        assertTempoDates("MOCKREQUEST1_B_1", "2022-11-12", "2024-05-12");
        assertTempoDates("MOCKREQUEST1_B_3", today.toString(), today.plusMonths(18).toString());
        assertTempoDates("MOCKREQUEST1_B_4", "2025-01-15", "2026-07-15");

        // the MSKWESRP delivery date must not leak into later updates from other cohorts
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        ccJson.setDate("2025-06-01 12:00");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        assertTempoDates("MOCKREQUEST1_B_3", "2025-06-01", "2026-12-01");
        assertTempoDates("MOCKREQUEST1_B_4", "2025-01-15", "2026-07-15");
    }

    /**
     * Samples that already have tempo data without dates, such as from a BAM complete event, also use
     * the date they were added to MSKWESRP.
     * @throws Exception
     */
    @Test
    public void testSampleWithTempoDataAddedToMskWesRpInitRunDate() throws Exception {
        tempoService.initAndSaveDefaultTempoData("MOCKREQUEST1_B_3", null);
        CohortCompleteJson mskWesRpJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        mskWesRpJson.setCohortId("MSKWESRP");
        cohortService.saveCohort(new Cohort(mskWesRpJson), Set.of("MOCKREQUEST1_B_3"));

        LocalDate today = LocalDate.now();
        assertTempoDates("MOCKREQUEST1_B_3", today.toString(), today.plusMonths(18).toString());

        // saving the tempo data again must not clear the dates
        Tempo tempo = new Tempo(sampleService.getSampleByInputId("MOCKREQUEST1_B_3"));
        tempoService.saveTempoData(tempo);
        assertTempoDates("MOCKREQUEST1_B_3", today.toString(), today.plusMonths(18).toString());
    }

    private Cohort saveProvisionalCohort(CohortCompleteJson ccJson) throws Exception {
        ccJson.setStatus("PROVISIONAL");
        ccJson.setDate(null);
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());
        return cohortService.getCohortByCohortId(ccJson.getCohortId());
    }

    private void assertTempoDates(String primaryId, String initialPipelineRunDate, String embargoDate)
            throws Exception {
        Tempo tempo = tempoService.getTempoDataBySamplePrimaryId(primaryId);
        Assertions.assertNotNull(tempo);
        Assertions.assertEquals(initialPipelineRunDate, tempo.getInitialPipelineRunDate());
        Assertions.assertEquals(embargoDate, tempo.getEmbargoDate());
    }

    @Test
    public void testCohortCompletePipelineVersionNull() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());

        Cohort cohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertNull(cohort.getLatestCohortComplete().getPipelineVersion());
    }

    @Test
    public void testCohortCompletePipelineVersionNotNull() throws Exception {
        CohortCompleteJson ccJson = getCohortEventData("mockCohortCompleteCCSPPPQQQQ");
        ccJson.setPipelineVersion("v2.3");
        cohortService.saveCohort(new Cohort(ccJson), ccJson.getTumorNormalPairsAsSet());

        Cohort cohort = cohortService.getCohortByCohortId("CCS_PPPQQQQ");
        Assertions.assertEquals("v2.3", cohort.getLatestCohortComplete().getPipelineVersion());
    }

    private CohortCompleteJson getCohortEventData(String dataIdentifier) throws JsonProcessingException {
        MockJsonTestData mockData = mockDataUtils.mockedTempoDataMap.get(dataIdentifier);
        CohortCompleteJson cohortCompleteData = mapper.readValue(mockData.getJsonString(),
                CohortCompleteJson.class);
        return cohortCompleteData;
    }

    private QcComplete getQcCompleteEventData(String dataIdentifier) throws JsonProcessingException {
        MockJsonTestData mockData = mockDataUtils.mockedTempoDataMap.get(dataIdentifier);
        Map<String, String> qcCompleteMap = mapper.readValue(mockData.getJsonString(), Map.class);
        QcComplete qcComplete = new QcComplete(qcCompleteMap.get("date"),
                qcCompleteMap.get("result"), qcCompleteMap.get("reason"),
                qcCompleteMap.get("status"));
        return qcComplete;
    }

    private MafComplete getMafCompleteEventData(String dataIdentifier) throws JsonProcessingException {
        MockJsonTestData mockData = mockDataUtils.mockedTempoDataMap.get(dataIdentifier);
        Map<String, String> mafCompleteMap = mapper.readValue(mockData.getJsonString(), Map.class);
        MafComplete mafComplete = new MafComplete(mafCompleteMap.get("date"),
                mafCompleteMap.get("normalPrimaryId"),
                mafCompleteMap.get("status"));
        return mafComplete;
    }

    private BamComplete getBamCompleteEventData(String dataIdentifier) throws JsonProcessingException {
        MockJsonTestData mockData = mockDataUtils.mockedTempoDataMap.get(dataIdentifier);
        Map<String, String> bamCompleteMap = mapper.readValue(mockData.getJsonString(), Map.class);
        return new BamComplete(bamCompleteMap.get("date"), bamCompleteMap.get("status"));
    }
}
