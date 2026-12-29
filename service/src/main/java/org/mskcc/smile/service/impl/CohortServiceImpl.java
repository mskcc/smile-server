package org.mskcc.smile.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.mskcc.smile.commons.JsonComparator;
import org.mskcc.smile.model.converter.ArrayMapConverter;
import org.mskcc.smile.model.tempo.Cohort;
import org.mskcc.smile.model.tempo.CohortComplete;
import org.mskcc.smile.model.tempo.CohortValidationStatus;
import org.mskcc.smile.persistence.neo4j.CohortCompleteRepository;
import org.mskcc.smile.persistence.neo4j.CohortRepository;
import org.mskcc.smile.persistence.neo4j.CohortValidationStatusRepository;
import org.mskcc.smile.service.CohortService;
import org.mskcc.smile.service.SmileSampleService;
import org.mskcc.smile.service.TempoService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 *
 * @author ochoaa
 */
@Component
public class CohortServiceImpl implements CohortService {
    @Autowired
    private JsonComparator jsonComparator;

    @Autowired
    private CohortRepository cohortRepository;

    @Autowired
    private CohortCompleteRepository cohortCompleteRepository;

    @Autowired
    private CohortValidationStatusRepository cohortValidationRepository;

    @Autowired
    private SmileSampleService sampleService;

    @Autowired @Lazy // prevents circular dependencies and initializes when component is first needed
    private TempoService tempoService;

    private final ArrayMapConverter arrayMapConverter = new ArrayMapConverter();

    private ObjectMapper mapper = new ObjectMapper();

    private static final Log LOG = LogFactory.getLog(CohortServiceImpl.class);
    private static final String MSKWESRP_COHORT_ID = "MSKWESRP";
    private static final String PROVISIONAL_STATUS = "PROVISIONAL";
    private static final int SAMPLE_CHUNK_SIZE = 50;

    @Override
    @Transactional(rollbackFor = {Exception.class})
    public void saveCohort(Cohort cohort, Set<String> sampleIds) throws Exception {
        // persist new cohort complete event to the db
        saveCohortComplete(cohort);
        // return early if no new samples to persist
        if (sampleIds == null || sampleIds.isEmpty()) {
            LOG.error("No samples to save for cohort: " + cohort.getCohortId()
                    + " - persisting cohort to SMILE and exiting.");
            return;
        }
        // persist changes to cohort sample list
        updateCohortSampleList(cohort, sampleIds);
    }

    @Override
    @Transactional(rollbackFor = {Exception.class})
    public void saveCohortComplete(Cohort cohort) throws Exception {
        // persist the new cohort-complete node via its own dedicated repository first -
        // CohortComplete declares no relationships of its own, so Neo4j-OGM's save() here
        // only ever touches that single node's properties (handled automatically, including
        // the endUsers/pmUsers @Convert(ArrayStringConverter.class) mapping) with zero
        // traversal risk, regardless of what's populated on the in-memory Cohort object
        CohortComplete savedCohortComplete = cohortCompleteRepository.save(
                cohort.getLatestCohortComplete());
        // link the new event to its cohort via a scoped, id-based match/merge - this never
        // touches the cohort's other relationships (e.g. its potentially large cohortSamples
        // list), unlike the generic repository save() which cascades the whole object graph
        cohortCompleteRepository.mergeCohortCompleteEvent(cohort.getCohortId(),
                savedCohortComplete.getId());

        // samples do not have an initial pipeline run date while their cohort is provisional, so
        // resolve the dates for all of its samples on delivery - not only for newly added samples
        if (isPromotedFromProvisional(cohort)) {
            List<String> primaryIds = sampleService.getSamplePrimaryIdsByCohortId(cohort.getCohortId());
            if (!primaryIds.isEmpty()) {
                LOG.info("Cohort " + cohort.getCohortId() + " is no longer provisional - updating TEMPO "
                        + "data for " + primaryIds.size() + " samples...");
                populateTempoData(primaryIds, resolveFallbackRunDate(cohort));
            }
        }
    }

    @Override
    public Cohort getCohortByCohortId(String cohortId) throws Exception {
        Cohort cohort = cohortRepository.findCohortByCohortId(cohortId);
        return getDetailedCohortData(cohort);
    }

    @Override
    public List<Cohort> getCohortsBySamplePrimaryId(String primaryId) throws Exception {
        return cohortRepository.findCohortsBySamplePrimaryId(primaryId);
    }

    @Override
    public Boolean hasUpdates(Cohort existingCohort, Cohort cohort) throws Exception {
        // check cohort complete data for updates first
        if (hasCohortCompleteUpdates(existingCohort, cohort)) {
            return Boolean.TRUE;
        }
        // check for change in status of the latest cohort complete event
        CohortComplete existingLatest = existingCohort.getLatestCohortComplete();
        CohortComplete incomingLatest = cohort.getLatestCohortComplete();
        if (existingLatest != null && incomingLatest != null
                && !StringUtils.isBlank(existingLatest.getStatus())
                && !StringUtils.isBlank(incomingLatest.getStatus())
                && (existingLatest.getStatus().equals("PROVISIONAL")
                && !existingLatest.getStatus().equals(incomingLatest.getStatus()))) {
            return Boolean.TRUE;
        }
        // check for changes to cohort sample list
        return hasCohortSampleListUpdates(existingCohort.getCohortSamplePrimaryIds(),
                cohort.getCohortSamplePrimaryIds());
    }

    @Override
    public Boolean hasCohortCompleteUpdates(Cohort existingCohort, Cohort cohort) throws Exception {
        String existingCohortComplete = mapper.writeValueAsString(existingCohort.getLatestCohortComplete());
        String currentCohortComplete = mapper.writeValueAsString(cohort.getLatestCohortComplete());
        return !jsonComparator.isConsistentGenericComparison(existingCohortComplete,
                currentCohortComplete);
    }

    @Override
    @Transactional(rollbackFor = {Exception.class})
    public Boolean updateCohortSamplesList(Cohort cohort, Set<String> sampleIds)
            throws Exception {
        try {
            cohortRepository.detachExistingCohortSamples(cohort.getCohortId());
            updateCohortSampleList(cohort, sampleIds);
            return Boolean.TRUE;
        } catch (Exception e) {
            LOG.error("Error updating cohort sample list: " + cohort.getCohortId(), e);
            return Boolean.FALSE;
        }
    }

    @Override
    @Transactional(rollbackFor = {Exception.class})
    public Boolean updateCohortValidationStatus(Cohort cohort) throws Exception {
        try {
            CohortValidationStatus savedValidationStatus
                    = cohortValidationRepository.save(cohort.getValidationStatus());
            cohortValidationRepository.mergeCohortValidationStatus(cohort.getCohortId(),
                    savedValidationStatus.getId());
            return Boolean.TRUE;
        } catch (Exception e) {
            LOG.error("Error updating cohort validation status: " + cohort.getCohortId(), e);
            return Boolean.FALSE;
        }
    }

    private Cohort getDetailedCohortData(Cohort cohort) throws Exception {
        if (cohort == null || cohort.getId() == null) {
            return null;
        }
        // get cohort samples
        cohort.setCohortSamples(sampleService.getSamplesByCohortId(cohort.getCohortId()));
        return cohort;
    }

    @Override
    public Boolean hasCohortSampleListUpdates(Set<String> existingSamples,
            Set<String> incomingSamples) throws Exception {
        return !incomingSamples.equals(existingSamples);
    }

    private Boolean updateCohortSampleList(Cohort cohort, Set<String> sampleIds) throws Exception {
        try {
            // process samples in chunks
            List<String> sampleIdList = new ArrayList<>(sampleIds);
            List<String> primaryIds = new ArrayList<>();
            List<String> unknownSamples = new ArrayList<>();
            boolean anyChunkMatched = false;

            for (int i = 0; i < sampleIdList.size(); i += SAMPLE_CHUNK_SIZE) {
                List<String> chunk = sampleIdList.subList(
                        i, Math.min(i + SAMPLE_CHUNK_SIZE, sampleIdList.size()));
                Map<String, Object> result = sampleService.getMatchedAndUnmatchedInputSampleIds(chunk);
                if (result.isEmpty()) {
                    LOG.warn("None of the samples in chunk [" + i + "-"
                            + Math.min(i + SAMPLE_CHUNK_SIZE, sampleIdList.size())
                            + "] are known to SMILE - skipping chunk.");
                    unknownSamples.addAll(chunk);
                    continue;
                }
                anyChunkMatched = true;
                List<String> chunkMatched = (List<String>) result.get("matchedPrimaryIds");
                if (chunkMatched != null) {
                    primaryIds.addAll(chunkMatched);
                }
                List<String> chunkUnmatched = (List<String>) result.get("unmatchedIds");
                if (chunkUnmatched != null) {
                    unknownSamples.addAll(chunkUnmatched);
                }
            }

            if (!anyChunkMatched) {
                LOG.error("None of the samples provided in the cohort sample list are known to SMILE.");
                return Boolean.FALSE;
            }

            // merge cohort-samples in chunks
            LOG.info("Adding cohort-sample edges in database for " + primaryIds.size() + " samples...");
            for (int i = 0; i < primaryIds.size(); i += SAMPLE_CHUNK_SIZE) {
                List<String> chunk = primaryIds.subList(
                        i, Math.min(i + SAMPLE_CHUNK_SIZE, primaryIds.size()));
                cohortRepository.addCohortSampleRelationship(cohort.getCohortId(), chunk);
            }
            LOG.info("Done.");

            populateTempoData(primaryIds, resolveFallbackRunDate(cohort));

            // log and report unknown samples for reference
            if (!unknownSamples.isEmpty()) {
                StringBuilder builder = new StringBuilder();
                builder.append("[TEMPO COHORT COMPLETE FAILED SAMPLES] Could not import ")
                        .append(unknownSamples.size())
                        .append(" samples for cohort ")
                        .append(cohort.getCohortId())
                        .append(": ")
                        .append(StringUtils.join(unknownSamples,", "));
                LOG.warn(builder.toString());
            }
            return Boolean.TRUE;
        } catch (Exception e) {
            LOG.error("Error during attempt to update-merge cohort sample list for cohort: "
                    + cohort.getCohortId(), e);
            return Boolean.FALSE;
        }
    }

    private void populateTempoData(List<String> primaryIds, String fallbackDate) throws Exception {
        // create tempo nodes for samples that do not already have tempo data in smile
        Map<String, Object> samplesByTempoStatus = tempoService.sortSamplesByTempoStatus(primaryIds);
        if (samplesByTempoStatus.containsKey("false")) {
            LOG.info("Creating TEMPO nodes for cohort samples...");
            List<String> samplesMissingTempoData = (List<String>) samplesByTempoStatus.get("false");
            int actual = 0;
            for (int i = 0; i < samplesMissingTempoData.size(); i += SAMPLE_CHUNK_SIZE) {
                List<String> chunk = samplesMissingTempoData.subList(
                        i, Math.min(i + SAMPLE_CHUNK_SIZE, samplesMissingTempoData.size()));
                actual += tempoService.batchCreateTempoNodesForSamplePrimaryIds(chunk, fallbackDate);
            }
            if (actual != samplesMissingTempoData.size()) {
                LOG.error("Actual number of TEMPO nodes created does not match expected. "
                        + "Actual = " + actual + ", expected = " + samplesMissingTempoData.size());
            } else {
                LOG.info("Number of TEMPO nodes created = " + samplesMissingTempoData.size());
            }
            LOG.info("Done");
        }

        // re-calculate the initial pipeline rundate, embargo date, and access level for samples
        // that already have tempo data in smile
        if (samplesByTempoStatus.containsKey("true")) {
            LOG.info("Updating TEMPO nodes for cohort samples...");
            List<String> samplesWithTempoData = (List<String>) samplesByTempoStatus.get("true");
            tempoService.batchUpdateTempoDataForSamplePrimaryIds(samplesWithTempoData, fallbackDate);
            LOG.info("Done. Number of TEMPO nodes updated = " + samplesWithTempoData.size());
        }
    }

    /**
     * Resolves the initial pipeline run date for samples without a stored
     * date that were not delivered in a cohort other than MSKWESRP.
     * @param cohort
     * @return String formatted as yyyy-MM-dd, or null if the cohort has not been delivered yet
     */
    private String resolveFallbackRunDate(Cohort cohort) {
        // cohort updates carry the original delivery date of the cohort, so
        // the date that samples are added to MSKWESRP is the current date
        if (MSKWESRP_COHORT_ID.equalsIgnoreCase(cohort.getCohortId())) {
            return LocalDate.now().toString();
        }
        CohortComplete latest = cohort.getLatestCohortComplete();
        if (isProvisional(latest)) {
            return null;
        }
        if (latest.getDate() != null && latest.getDate().matches("\\d{4}-\\d{2}-\\d{2}.*")) {
            return latest.getDate().substring(0, 10);
        }
        // delivered without a valid date so use the date that the event was received
        return latest.getImportDate() == null ? LocalDate.now().toString()
                : Instant.ofEpochMilli(latest.getImportDate())
                        .atZone(ZoneId.systemDefault()).toLocalDate().toString();
    }

    private boolean isProvisional(CohortComplete cohortComplete) {
        return PROVISIONAL_STATUS.equalsIgnoreCase(cohortComplete.getStatus());
    }

    /**
     * Returns true if the latest cohort complete event
     * is the one that changed the cohort from provisional to delivered.
     * @param cohort
     * @return boolean
     */
    private boolean isPromotedFromProvisional(Cohort cohort) {
        CohortComplete latest = cohort.getLatestCohortComplete(); // also sorts the list by import date
        List<CohortComplete> events = cohort.getCohortCompleteList();
        return events.size() > 1 && !StringUtils.isBlank(latest.getStatus()) && !isProvisional(latest)
                && isProvisional(events.get(events.size() - 2));
    }
}
