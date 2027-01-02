package org.ecocean.api;

import java.util.List;
import org.ecocean.Encounter;
import org.ecocean.genetics.BiologicalMeasurement;
import org.ecocean.genetics.GeneticAnalysis;
import org.ecocean.genetics.Locus;
import org.ecocean.genetics.MicrosatelliteMarkersAnalysis;
import org.ecocean.genetics.MitochondrialDNAAnalysis;
import org.ecocean.genetics.SexAnalysis;
import org.ecocean.genetics.TissueSample;
import org.json.JSONArray;
import org.json.JSONObject;

/** Lab records are not indexed in full. Read only samples attached to visible encounters. */
final class IndividualSamples {
    private IndividualSamples() {}

    static JSONArray read(List<Encounter> visible) {
        JSONArray rows = new JSONArray();
        for (Encounter enc : visible) {
            List<TissueSample> samples = enc.getTissueSamples();
            if (samples == null) continue;
            for (TissueSample sample : samples) {
                // The owning encounter, not a possibly obsolete stored number, supplies the link.
                if (sample == null) continue;
                JSONArray analyses = new JSONArray();
                if (sample.getGeneticAnalyses() != null) {
                    for (GeneticAnalysis analysis : sample.getGeneticAnalyses()) {
                        if (analysis != null) analyses.put(analysis(analysis));
                    }
                }
                JSONObject details = new JSONObject().put("alternateId", sample.getAlternateSampleID())
                    .put("tissue", sample.getTissueType()).put("preservation", sample.getPreservationMethod())
                    .put("lab", sample.getStorageLabID()).put("permit", sample.getPermit())
                    .put("state", sample.getState()).put("protocol", sample.getSamplingProtocol())
                    .put("effort", sample.getSamplingEffort()).put("fieldNumber", sample.getFieldNumber())
                    .put("notes", sample.getFieldNotes()).put("remarks", sample.getEventRemarks())
                    .put("start", sample.getEventStartDate()).put("end", sample.getEventEndDate())
                    .put("institution", sample.getInstitutionID()).put("institutionCode", sample.getInstitutionCode())
                    .put("collection", sample.getCollectionID()).put("collectionCode", sample.getCollectionCode())
                    .put("dataset", sample.getDatasetID()).put("datasetName", sample.getDatasetName());
                rows.put(new JSONObject().put("sampleId", sample.getSampleID()).put("encounterId", enc.getId())
                    .put("details", details).put("analyses", analyses));
            }
        }
        return rows;
    }

    private static JSONObject analysis(GeneticAnalysis analysis) {
        JSONObject data = new JSONObject().put("id", analysis.getAnalysisID()).put("type", analysis.getAnalysisType())
            .put("lab", analysis.getProcessingLabName()).put("taskId", analysis.getProcessingLabTaskID())
            .put("contact", analysis.getProcessingLabContactName())
            .put("contactDetails", analysis.getProcessingLabContactDetails());
        if (analysis instanceof MitochondrialDNAAnalysis)
            data.put("haplotype", ((MitochondrialDNAAnalysis)analysis).getHaplotype());
        if (analysis instanceof SexAnalysis) data.put("sex", ((SexAnalysis)analysis).getSex());
        if (analysis instanceof BiologicalMeasurement) {
            BiologicalMeasurement measurement = (BiologicalMeasurement)analysis;
            data.put("measurement", measurement.getMeasurementType()).put("value", measurement.getValue())
                .put("units", measurement.getUnits()).put("protocol", measurement.getSamplingProtocol());
        }
        if (analysis instanceof MicrosatelliteMarkersAnalysis) {
            JSONArray loci = new JSONArray();
            List<Locus> recorded = ((MicrosatelliteMarkersAnalysis)analysis).getLoci();
            if (recorded != null) {
                for (Locus locus : recorded) {
                    if (locus == null) continue;
                    JSONArray alleles = new JSONArray();
                    for (int i = 0; i < 4; i++) {
                        Integer allele = locus.getAllele(i);
                        if (allele != null) alleles.put(allele);
                    }
                    loci.put(new JSONObject().put("name", locus.getName()).put("alleles", alleles));
                }
            }
            data.put("loci", loci);
        }
        return data;
    }
}
