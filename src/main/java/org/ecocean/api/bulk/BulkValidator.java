// validates field + value(s)
package org.ecocean.api.bulk;

import java.time.Year;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

import org.ecocean.api.ApiException;
import org.ecocean.api.SiteSettings;
import org.ecocean.Annotation;
import org.ecocean.CommonConfiguration;
import org.ecocean.LocationID;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.Util;

public class BulkValidator {
    public static final Set<String> FIELD_NAMES = new HashSet<>(Arrays.asList(
        "Encounter.alternateID", "Encounter.behavior", "Encounter.catalogNumber",
        "Encounter.country", "Encounter.dateInMilliseconds", "Encounter.day",
        "Encounter.decimalLatitude", "Encounter.decimalLongitude", "Encounter.depth",
        "Encounter.distinguishingScar", "Encounter.elevation", "Encounter.genus",
        "Encounter.groupKey", "Encounter.groupRole", "Encounter.hour", "Encounter.id",
        "Encounter.identificationRemarks", "Encounter.individualID", "Encounter.latitude",
        "Encounter.lifeStage",
        "Encounter.livingStatus", "Encounter.locationID", "Encounter.longitude",
        "Encounter.minutes", "Encounter.month", "Encounter.sightingID", "Encounter.sightingRemarks",
        "Encounter.otherCatalogNumbers", "Encounter.patterningCode", "Encounter.project",
        "Encounter.researcherComments", "Encounter.sex", "Encounter.specificEpithet",
        "Encounter.state", "Encounter.submitterID", "Encounter.submitterName",
        "Encounter.submitterOrganization", "Encounter.verbatimLocality", "Encounter.year",
        "MarkedIndividual.individualID", "MarkedIndividual.name", "MarkedIndividual.nickName",
        "MarkedIndividual.nickname", "Membership.role", "MicrosatelliteMarkersAnalysis.alleleNames",
        "MicrosatelliteMarkersAnalysis.analysisID", "MitochondrialDNAAnalysis.haplotype",
        "Sighting.bearing", "Sighting.bestGroupSizeEstimate", "Sighting.comments",
        "Sighting.dateInMilliseconds", "Sighting.day", "Sighting.decimalLatitude",
        "Sighting.decimalLongitude", "Sighting.distance", "Sighting.effortCode",
        "Sighting.fieldStudySite", "Sighting.fieldSurveyCode", "Sighting.groupBehavior",
        "Sighting.groupComposition", "Sighting.hour", "Sighting.humanActivityNearby",
        "Sighting.individualCount", "Sighting.initialCue", "Sighting.maxGroupSizeEstimate",
        "Sighting.millis", "Sighting.minGroupSizeEstimate", "Sighting.minutes", "Sighting.month",
        "Sighting.monitoringZone", "Sighting.numAdults", "Sighting.numCalves",
        "Sighting.numJuveniles", "Sighting.observer", "Sighting.sightingID", "Sighting.seaState",
        "Sighting.groupSize", "Sighting.numSubAdults", "Sighting.numAdultMales",
        "Sighting.numAdultFemales", "Sighting.numSubFemales", "Sighting.numSubMales",
        "Sighting.seaSurfaceTemp", "Sighting.seaSurfaceTemperature", "Sighting.swellHeight",
        "Sighting.terrain", "Sighting.transectBearing", "Sighting.transectName",
        "Sighting.vegetation", "Sighting.visibilityIndex", "Sighting.wp", "Sighting.year",
        "SatelliteTag.serialNumber", "SexAnalysis.processingLabTaskID", "SexAnalysis.sex",
        "SocialUnit.socialUnitName", "Survey.comments", "Survey.id", "Survey.type", "Survey.vessel",
        "SurveyTrack.vesselID", "TissueSample.sampleID", "TissueSample.tissueType"));

    // bulk-import boxes (spec 4.1): the per-photo box columns, Encounter.mediaAsset{N}.<suffix>
    public static final List<String> BOX_SUFFIXES = List.of("bbox", "iaClass", "viewpoint",
        "theta", "bboxSource");
    // radians; the same bound Annotation.createFromApi applies to a manual annotation's theta
    public static final double THETA_LIMIT = 6.2832;
    // highest index for numbered columns (Encounter.mediaAsset#, keyword#, ...); matches the
    // submissions API slot limit
    public static final int MAX_INDEX = 199;

    public static final Set<String> FIELD_NAMES_INDEXABLE = new HashSet<>(Arrays.asList(
        "Encounter.keyword#", "Encounter.mediaAsset#", "Encounter.mediaAsset#.keywords",
        "Encounter.mediaAsset#.bbox", "Encounter.mediaAsset#.iaClass",
        "Encounter.mediaAsset#.viewpoint", "Encounter.mediaAsset#.theta",
        "Encounter.mediaAsset#.bboxSource",
        "Encounter.project#.projectIdPrefix", "Encounter.project#.researchProjectName",
        "Encounter.project#.ownerUsername", "Encounter.quality#",
        "Encounter.submitter#.affiliation", "Encounter.submitter#.emailAddress",
        "Encounter.submitter#.fullName", "Encounter.informOther#.emailAddress",
        "Encounter.photographer#.emailAddress", "MicrosatelliteMarkersAnalysis.alleles#",
        "MarkedIndividual.name#.label", "MarkedIndividual.name#.value"));

    public static final Set<String> FIELD_NAMES_REQUIRED = new HashSet<>(Arrays.asList(
        "Encounter.genus", "Encounter.specificEpithet"));

    // this is for frontend, and it contains "minimally supported" fields: those which will NOT be
    // validated, but just accepted as-is and set on appropriate object
    public static final Set<String> MINIMAL_FIELD_NAMES_STRING = new HashSet<>(Arrays.asList(
        "Encounter.alternateID", "Encounter.distinguishingScar", "Encounter.groupKey",
        "Encounter.groupRole",
        "Encounter.identificationRemarks", "Encounter.individualID", "Encounter.sightingID",
        "Encounter.sightingRemarks", "Encounter.otherCatalogNumbers", "Encounter.patterningCode",
        "Encounter.submitterName", "Encounter.submitterOrganization", "MarkedIndividual.name",
        "MarkedIndividual.nickname", "MarkedIndividual.nickName", "Membership.role",
        "MicrosatelliteMarkersAnalysis.alleleNames", "MicrosatelliteMarkersAnalysis.analysisID",
        "MitochondrialDNAAnalysis.haplotype", "Sighting.comments", "Sighting.fieldStudySite",
        "Sighting.groupBehavior", "Sighting.groupComposition", "Sighting.humanActivityNearby",
        "Sighting.initialCue", "Sighting.monitoringZone", "Sighting.observer",
        "Sighting.sightingID", "Sighting.terrain", "Sighting.transectName", "Sighting.vegetation",
        "SatelliteTag.serialNumber", "SexAnalysis.processingLabTaskID", "SocialUnit.socialUnitName",
        "Survey.comments", "Survey.id", "Survey.type", "SurveyTrack.vesselID", "Survey.vessel",
        "TissueSample.tissueType"));
    public static final Set<String> MINIMAL_FIELD_NAMES_INT = new HashSet<>(Arrays.asList(
        "Sighting.fieldSurveyCode", "Sighting.groupSize", "Sighting.individualCount",
        "Sighting.maxGroupSizeEstimate", "Sighting.minGroupSizeEstimate",
        "Sighting.numAdultFemales", "Sighting.numAdultMales", "Sighting.numAdults",
        "Sighting.numCalves", "Sighting.numJuveniles", "Sighting.numSubAdults",
        "Sighting.numSubFemales", "Sighting.numSubMales", "Sighting.seaState",
        "Sighting.visibilityIndex", "Sighting.wp"));
    public static final Set<String> MINIMAL_FIELD_NAMES_DOUBLE = new HashSet<>(Arrays.asList(
        "Encounter.depth", "Encounter.elevation", "Sighting.bearing",
        "Sighting.bestGroupSizeEstimate", "Sighting.distance", "Sighting.effortCode",
        "Sighting.seaSurfaceTemp", "Sighting.seaSurfaceTemperature", "Sighting.swellHeight",
        "Sighting.transectBearing"));

    // true aliases: columns the importer reads through the same setter. The canonical name is first.
    public static final String[][] FIELD_ALIASES = {
        { "Encounter.id", "Encounter.catalogNumber" },
        { "Encounter.sightingID", "Sighting.sightingID" },
        { "Encounter.individualID", "MarkedIndividual.individualID" },
        { "Encounter.decimalLatitude", "Encounter.latitude", "Sighting.decimalLatitude" },
        { "Encounter.decimalLongitude", "Encounter.longitude", "Sighting.decimalLongitude" },
        { "Encounter.dateInMilliseconds", "Sighting.dateInMilliseconds", "Sighting.millis" },
        { "Encounter.year", "Sighting.year" },
        { "Encounter.month", "Sighting.month" },
        { "Encounter.day", "Sighting.day" },
        { "Encounter.hour", "Sighting.hour" },
        { "Encounter.minutes", "Sighting.minutes" },
        { "MarkedIndividual.nickName", "MarkedIndividual.nickname" },
        { "Sighting.fieldSurveyCode", "Survey.id" },
        { "Sighting.seaSurfaceTemp", "Sighting.seaSurfaceTemperature" },
        { "Survey.vessel", "SurveyTrack.vesselID" },
        { "TissueSample.sampleID", "MicrosatelliteMarkersAnalysis.analysisID",
          "SexAnalysis.processingLabTaskID" }
    };

    // Keyword.readableName is persisted without an explicit column length, so it is
    // created as VARCHAR(255) (column READABLENAME). Longer values fail on persist (#1842).
    public static final int MAX_KEYWORD_LENGTH = 255;

    // a date is given as millis OR as calendar fields, never both
    public static final String[] DATE_EXCLUSIVE = {
        "Encounter.dateInMilliseconds", "Sighting.dateInMilliseconds", "Sighting.millis",
        "Encounter.year", "Sighting.year"
    };

    public static final Set<String> DATE_MILLIS_FIELDS = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList("Encounter.dateInMilliseconds",
        "Sighting.dateInMilliseconds", "Sighting.millis")));
    public static final Set<String> DATE_CALENDAR_FIELDS = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList("Encounter.year", "Encounter.month", "Encounter.day",
        "Encounter.hour", "Encounter.minutes", "Sighting.year", "Sighting.month",
        "Sighting.day", "Sighting.hour", "Sighting.minutes")));

    // different columns that end up on the same target when both are present
    public static final String[][] SAME_TARGET_FIELDS = {
        { "Encounter.behavior", "Sighting.groupBehavior" },
        { "Sighting.comments", "Survey.comments" }
    };

    // the FIELD_ALIASES rows, with DATE_EXCLUSIVE in place of the millis row. Order matters: a
    // row's synonym error is the last set that names its column (validateFields puts them in
    // this order), so DATE_EXCLUSIVE comes before the year row, as it always has
    public static final String[][] FIELD_NAME_SYNONYMS;
    static {
        List<String[]> rows = new ArrayList<String[]>();
        for (String[] alias : FIELD_ALIASES)
            rows.add(DATE_MILLIS_FIELDS.contains(alias[0]) ? DATE_EXCLUSIVE : alias);
        FIELD_NAME_SYNONYMS = rows.toArray(new String[0][]);
    }

    // the first member of the alias row the name belongs to, else the name itself
    public static String canonicalFieldName(String fieldName) {
        for (String[] alias : FIELD_ALIASES) {
            for (String member : alias) {
                if (member.equals(fieldName)) return alias[0];
            }
        }
        return fieldName;
    }

    // a copy of src under another field name: same value, slot recomputed, no re-validation
    public static BulkValidator rebound(BulkValidator src, String destFieldName) {
        try {
            return new BulkValidator(destFieldName, src.value, indexIntValue(destFieldName),
                    indexPrefixValue(destFieldName));
        } catch (BulkValidatorException ex) {
            throw new IllegalArgumentException("cannot rebound onto " + destFieldName, ex);
        }
    }

    private String fieldName = null;
    private Object value = null;
    private int indexInt = -3;
    private String indexPrefix = null;

/*
    // this constructor should only be used by sub-classes, as it does not
    // do any actual validation (in sub-classes it is done by those constructors)
    public BulkValidator(String fieldName, Object value)
    throws BulkValidatorException {
        this.fieldName = fieldName;
        this.value = value;
    }
 */
    // no validation: see rebound()
    private BulkValidator(String fieldName, Object value, int indexInt, String indexPrefix) {
        this.fieldName = fieldName;
        this.value = value;
        this.indexInt = indexInt;
        this.indexPrefix = (indexInt >= 0) ? indexPrefix : null;
    }

    public BulkValidator(String fieldNamePassed, Object valuePassed, Shepherd myShepherd)
    throws BulkValidatorException {
        indexInt = indexIntValue(fieldNamePassed); // bonus: this throws exception if invalid fieldName
        if (indexInt >= 0) indexPrefix = indexPrefixValue(fieldNamePassed);
        fieldName = fieldNamePassed;
        value = validateValue(fieldNamePassed,
            (valuePassed == JSONObject.NULL ? null : valuePassed), myShepherd);
    }

    public boolean isIndexed() {
        return (indexInt >= 0);
    }

    public int getIndexInt() {
        return indexInt;
    }

    public String getIndexPrefix() {
        return indexPrefix;
    }

    public boolean indexPrefixEquals(String val) {
        if (indexPrefix == null) return false;
        return indexPrefix.equals(val);
    }

    public String getFieldName() {
        return fieldName;
    }

    public Object getValue() {
        return value;
    }

    public boolean valueIsNull() {
        return (value == null);
    }

    public String getValueString() {
        if (value == null) return null;
        return value.toString();
    }

    // specialty, but handy/common
    public String getValueStringTrimmedNonEmpty() {
        return blankToNull(value);
    }

    public Double getValueDouble() {
        if (value == null) return null;
        if (value instanceof Double) return (Double)value;
        System.out.println("not a Double: " + value);
        return null;
    }

    public Integer getValueInteger() {
        if (value == null) return null;
        if (value instanceof Integer) return (Integer)value;
        System.out.println("not an Integer: " + value);
        return null;
    }

    public Long getValueLong() {
        if (value == null) return null;
        if (value instanceof Long) return (Long)value;
        if (value instanceof Integer) {
            Integer i = (Integer)value;
            return i.longValue();
        }
        System.out.println("not a Long: " + value);
        return null;
    }

    public static boolean isValidFieldName(String fieldName) {
        if (fieldName == null) return false;
        if (FIELD_NAMES.contains(fieldName)) return true;
        if (getRawIndexableFieldName(fieldName) != null) return true;
        if (isMeasurementFieldName(fieldName)) return true;
        if (isLabeledKeywordFieldName(fieldName)) return true;
        return false;
    }

    // returns -1 if valid field but not indexable, -2 if could not parse where int should be
    public static int indexIntValue(String fieldName)
    throws BulkValidatorException {
        if (!isValidFieldName(fieldName))
            throw new BulkValidatorException("invalid fieldName: " + fieldName,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_UNKNOWN_FIELDNAME, fieldName);
        String raw = getRawIndexableFieldName(fieldName);
        if (raw == null) return -1;
        Matcher m = indexPattern(raw).matcher(fieldName);
        if (!m.find()) return -2;
        int index;
        try {
            index = Integer.parseInt(m.group(1));
        } catch (NumberFormatException ex) {
            index = Integer.MAX_VALUE; // more digits than an int holds
        }
        // callers pad lists up to the index, so a huge index would cost memory and time
        if (index > MAX_INDEX)
            throw new BulkValidatorException("index in " + fieldName + " is above the maximum of " +
                    MAX_INDEX, ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
        return index;
    }

    // will return null if valid fieldName, but not indexable
    public static String indexPrefixValue(String fieldName)
    throws BulkValidatorException {
        if (!isValidFieldName(fieldName))
            throw new BulkValidatorException("invalid fieldName: " + fieldName,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_UNKNOWN_FIELDNAME, fieldName);
        String raw = getRawIndexableFieldName(fieldName);
        if (raw == null) return null;
        return raw.replace("#", "");
    }

    private static String rawToRegex(String prefix) {
        String regex = "^" + prefix.replace(".", "\\.") + "$";

        return regex.replace("#", "(\\d+)");
    }

    // the indexable names are a fixed list and these lookups run per column per row
    private static final Map<String, Pattern> INDEX_PATTERNS =
        new java.util.concurrent.ConcurrentHashMap<String, Pattern>();

    private static Pattern indexPattern(String raw) {
        return INDEX_PATTERNS.computeIfAbsent(raw, r -> Pattern.compile(rawToRegex(r)));
    }

    private static String getRawIndexableFieldName(String fieldName) {
        for (String ifn : FIELD_NAMES_INDEXABLE) {
            if (indexPattern(ifn).matcher(fieldName).matches()) return ifn;
        }
        return null;
    }

    private static void validateKeywordLength(String keyword, String fieldName)
    throws BulkValidatorException {
        if (keyword.length() > MAX_KEYWORD_LENGTH)
            throw new BulkValidatorException("keyword must be " + MAX_KEYWORD_LENGTH +
                    " characters or fewer (has " + keyword.length() + ")",
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
    }

    public static Object validateValue(String fieldName, Object value, Shepherd myShepherd)
    throws BulkValidatorException {
        if (!isValidFieldName(fieldName))
            throw new BulkValidatorException("invalid fieldName: " + fieldName,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_UNKNOWN_FIELDNAME, fieldName);
        switch (fieldName) {
        case "Encounter.groupKey":
            if (value == null) return null;
            if (!(value instanceof String))
                throw new BulkValidatorException("groupKey must be text",
                        ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
            return blankToNull(value);
        case "Encounter.id":
        case "Encounter.catalogNumber":
            if (value == null) return null;
            if (!Util.isUUID(value.toString()))
                throw new BulkValidatorException("must be proper UUID",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value.toString();

        case "Encounter.year":
        case "Sighting.year":
            Integer intVal = tryInteger(value);
            if (intVal == null) return null;
            if (intVal < 1000)
                throw new BulkValidatorException("year value too small",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return intVal;

        case "Encounter.month":
        case "Sighting.month":
            intVal = tryInteger(value);
            if (intVal == null) return null;
            if (intVal < 1)
                throw new BulkValidatorException("month value too small",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            if (intVal > 12)
                throw new BulkValidatorException("month value too large",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return intVal;

        case "Encounter.day":
        case "Sighting.day":
            intVal = tryInteger(value);
            if (intVal == null) return null;
            if (intVal < 1)
                throw new BulkValidatorException("day value too small",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            if (intVal > 31)
                throw new BulkValidatorException("day value too large",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            // note: to validate upper bound based on month, this must be done through BulkImportUtil.validateRow()
            return intVal;

        case "Encounter.hour":
        case "Sighting.hour":
            intVal = tryInteger(value);
            if (intVal == null) return null;
            if (intVal < 0)
                throw new BulkValidatorException("hour value too small",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            if (intVal > 23)
                throw new BulkValidatorException("hour value too large",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return intVal;

        case "Encounter.minutes":
        case "Sighting.minutes":
            intVal = tryInteger(value);
            if (intVal == null) return null;
            if (intVal < 0)
                throw new BulkValidatorException("minutes value too small",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            if (intVal > 59)
                throw new BulkValidatorException("minutes value too large",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return intVal;

        case "Sighting.dateInMilliseconds":
        case "Sighting.millis":
        case "Encounter.dateInMilliseconds":
            Long longVal = tryLong(value);
            if (longVal == null) return null;
            if (longVal > System.currentTimeMillis())
                throw new BulkValidatorException("date cannot be in the future",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return longVal;

        case "Encounter.decimalLatitude":
        case "Encounter.latitude":
        case "Sighting.decimalLatitude":
            Double doubleVal = tryDouble(value);
            if (doubleVal == null) return null;
            if (!Util.isValidDecimalLatitude(doubleVal))
                throw new BulkValidatorException("invalid " + fieldName + " value: " + doubleVal,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return doubleVal;

        case "Encounter.decimalLongitude":
        case "Encounter.longitude":
        case "Sighting.decimalLongitude":
            doubleVal = tryDouble(value);
            if (doubleVal == null) return null;
            if (!Util.isValidDecimalLongitude(doubleVal))
                throw new BulkValidatorException("invalid " + fieldName + " value: " + doubleVal,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return doubleVal;

        case "Encounter.locationID":
            if ((value != null) && !LocationID.isValidLocationID(value.toString()))
                throw new BulkValidatorException("invalid location value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.sex":
            if ((value != null) && !Arrays.asList(SiteSettings.VALUES_SEX).contains(value))
                throw new BulkValidatorException("invalid sex value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.state":
            if ((value != null) &&
                !Arrays.asList(SiteSettings.VALUES_ENCOUNTER_STATES).contains(value))
                throw new BulkValidatorException("invalid state value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.lifeStage":
            if ((value != null) && !CommonConfiguration.getIndexedPropertyValues("lifeStage",
                myShepherd.getContext()).contains(value))
                throw new BulkValidatorException("invalid lifeStage value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.livingStatus":
            if ((value != null) && !CommonConfiguration.getIndexedPropertyValues("livingStatus",
                myShepherd.getContext()).contains(value))
                throw new BulkValidatorException("invalid livingStatus value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.country":
            if ((value != null) && !Util.getCountries().contains(value))
                throw new BulkValidatorException("invalid country value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.identificationRemarks":
            if ((value != null) && !Util.getIdentificationRemarksValues().contains(value))
                throw new BulkValidatorException("invalid identificationRemarks value: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        case "Encounter.submitterID":
            if ("public".equals(value)) return value;
            if ((value != null) && (myShepherd.getUser(value.toString()) == null))
                throw new BulkValidatorException("invalid username: " + value,
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return value;

        // generic (positive) ints
        case "Sighting.fieldSurveyCode":
        case "Sighting.groupSize":
        case "Sighting.individualCount":
        case "Sighting.maxGroupSizeEstimate":
        case "Sighting.minGroupSizeEstimate":
        case "Sighting.numAdultFemales":
        case "Sighting.numAdultMales":
        case "Sighting.numAdults":
        case "Sighting.numCalves":
        case "Sighting.numJuveniles":
        case "Sighting.numSubAdults":
        case "Sighting.numSubFemales":
        case "Sighting.numSubMales":
            if (value == null) return null;
            intVal = tryInteger(value);
            if (intVal < 0)
                throw new BulkValidatorException("integer must be 0 or larger",
                        ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
            return intVal;

        // generic (can be negative) ints
        case "Sighting.seaState":
        case "Sighting.wp":
        case "Sighting.visibilityIndex":
            return tryInteger(value);

        // generic doubles
        case "Encounter.depth":
        case "Encounter.elevation":
        case "Sighting.effortCode":
        case "Sighting.seaSurfaceTemp":
        case "Sighting.seaSurfaceTemperature":
        case "Sighting.swellHeight":
        case "Sighting.transectBearing":
        case "Sighting.bearing":
        case "Sighting.bestGroupSizeEstimate":
        case "Sighting.distance":
            return tryDouble(value);
        }
        // now we validate prefixed ones
        String prefix = indexPrefixValue(fieldName);
        if (prefix != null)
            switch (prefix) {
            case "Encounter.submitter.emailAddress":
            case "Encounter.photographer.emailAddress":
            case "Encounter.informOther.emailAddress":
                if (value == null) return null;
                if (!Util.isValidEmailAddress(value.toString()))
                    throw new BulkValidatorException("invalid email address",
                            ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
                return value;

/* no longer supported
            case "Sighting.taxonomy":
                if (value == null) return null;
                throw new BulkValidatorException("not yet supporting validating Sighting.taxonomy",
                        ApiException.ERROR_RETURN_CODE_INVALID);
 */
            case "Encounter.quality": {
                Double q;
                try {
                    q = tryDouble(value);
                } catch (BulkValidatorException ex) {
                    throw new BulkValidatorException("invalid quality value: " + value,
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                }
                if ((q != null) && !Double.isFinite(q))
                    throw new BulkValidatorException("quality must be a finite number: " + value,
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                return q;
            }
            // bulk-import boxes (spec 4.1 / 4.2 field layer)
            case "Encounter.mediaAsset.bbox": {
                String text = blankToNull(value);
                if (text == null) return null;
                return canonicalBbox(parseBbox(text, fieldName));
            }
            case "Encounter.mediaAsset.iaClass": {
                String text = blankToNull(value);
                if (text == null) return null;
                if (text.length() > 64)
                    throw new BulkValidatorException("iaClass longer than 64 characters",
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                return text;
            }
            case "Encounter.mediaAsset.viewpoint": {
                String text = blankToNull(value);
                if (text == null) return null;
                if (!Annotation.isValidViewpoint(text))
                    throw new BulkValidatorException("invalid viewpoint value: " + text,
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                return text;
            }
            case "Encounter.mediaAsset.theta": {
                if (value instanceof Double) return checkTheta((Double)value, fieldName);
                String text = blankToNull(value);
                if (text == null) return null;
                Double theta;
                try {
                    theta = Double.valueOf(text);
                } catch (Exception ex) {
                    throw new BulkValidatorException("invalid theta value: " + text,
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                }
                return checkTheta(theta, fieldName);
            }
            case "Encounter.mediaAsset.bboxSource": {
                String text = blankToNull(value);
                if (text == null) return null;
                if (text.length() > 128)
                    throw new BulkValidatorException("bboxSource longer than 128 characters",
                            ApiException.ERROR_RETURN_CODE_INVALID,
                            BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
                return text;
            }
            }
        // now we validate, um, weird ones
        if (fieldName.matches("^Encounter\\.keyword\\d+$")) {
            if (value == null) return null;
            validateKeywordLength(value.toString(), fieldName);
            return value.toString();
        }
        if (fieldName.matches("^Encounter\\.mediaAsset\\d+\\.keywords$")) {
            if (value == null) return null;
            // multiple keywords are delimited by underscore (see BulkImporter)
            for (String keyword : value.toString().split("_")) {
                validateKeywordLength(keyword, fieldName);
            }
            return value.toString();
        }
        int offset = BulkImportUtil.findMeasurementOffset(fieldName);
        if (offset >= 0) return tryDouble(value);
        offset = BulkImportUtil.findMeasurementSamplingProtocolOffset(fieldName);
        if (offset >= 0) return value;
        String kwLabel = BulkImportUtil.getLabeledKeywordLabel(fieldName);
        if (kwLabel != null) {
            if (value == null) return null; // null is okay (just dont set keyword)
            if (BulkImportUtil.isValidLabeledKeywordValue(kwLabel, value.toString())) return value;
            throw new BulkValidatorException("LabeledKeyword " + kwLabel + " cannot accept value " +
                    value, ApiException.ERROR_RETURN_CODE_INVALID, null, fieldName);
        }
        // probably should never get to this point, so worth noting
        System.out.println("INFO: validateValue() fell through with fieldName=" + fieldName +
            " and value=" + value);
        return value;
        // throw new BulkValidatorException("unknown error on fieldName validation: " + fieldName, ApiException.ERROR_RETURN_CODE_UNKNOWN);
    }

    // trimmed text, or null when the value is null or blank (an empty spreadsheet cell)
    private static String blankToNull(Object value) {
        if (value == null) return null;
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static Double checkTheta(Double theta, String fieldName)
    throws BulkValidatorException {
        if ((theta == null) || !Double.isFinite(theta) || (theta < -THETA_LIMIT) ||
            (theta > THETA_LIMIT))
            throw new BulkValidatorException("theta must be a finite number of radians between -" +
                    THETA_LIMIT + " and " + THETA_LIMIT + ": " + theta,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
        return theta;
    }

    /**
     * Bulk-import boxes (spec 4.1, decision 1): parses "x,y,width,height", four integers in the
     * stored image's raw pixel grid, whitespace tolerated; x,y >= 0 and width,height >= 1. Throws
     * the four-argument exception naming {@code fieldName} on any violation.
     */
    public static int[] parseBbox(String text, String fieldName)
    throws BulkValidatorException {
        String[] parts = (text == null) ? new String[0] : text.split(",", -1);
        if (parts.length != 4)
            throw new BulkValidatorException("bbox must be x,y,width,height: " + text,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
        int[] box = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                box[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException ex) {
                throw new BulkValidatorException("bbox must be four integers x,y,width,height: " +
                        text, ApiException.ERROR_RETURN_CODE_INVALID,
                        BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
            }
        }
        if ((box[0] < 0) || (box[1] < 0))
            throw new BulkValidatorException("bbox x and y must be >= 0: " + text,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
        if ((box[2] < 1) || (box[3] < 1))
            throw new BulkValidatorException("bbox width and height must be >= 1: " + text,
                    ApiException.ERROR_RETURN_CODE_INVALID,
                    BulkValidatorException.TYPE_INVALID_VALUE, fieldName);
        return box;
    }

    // the canonical wire form of a parsed box: "x,y,width,height" with no spaces
    public static String canonicalBbox(int[] box) {
        return box[0] + "," + box[1] + "," + box[2] + "," + box[3];
    }

    private static Integer tryInteger(Object value)
    throws BulkValidatorException {
        if (value == null) return null;
        if (value instanceof Integer) return (Integer)value;
        try {
            return Integer.valueOf(value.toString());
        } catch (Exception ex) {
            throw new BulkValidatorException("error parsing integer: " + ex,
                    ApiException.ERROR_RETURN_CODE_INVALID);
        }
    }

    private static Long tryLong(Object value)
    throws BulkValidatorException {
        if (value == null) return null;
        if (value instanceof Long) return (Long)value;
        try {
            return Long.valueOf(value.toString());
        } catch (Exception ex) {
            throw new BulkValidatorException("error parsing long: " + ex,
                    ApiException.ERROR_RETURN_CODE_INVALID);
        }
    }

    private static Double tryDouble(Object value)
    throws BulkValidatorException {
        if (value == null) return null;
        if (value instanceof Double) return (Double)value;
        try {
            return Double.valueOf(value.toString());
        } catch (Exception ex) {
            throw new BulkValidatorException("error parsing double: " + ex,
                    ApiException.ERROR_RETURN_CODE_INVALID);
        }
    }

    public String toString() {
        String str = fieldName;

        if (indexPrefix != null) {
            str += "[" + indexPrefix + ":" + indexInt + "]";
        }
        str += " value=(" + value + ")";
        return str;
    }

    public static JSONObject minimalFieldsJson() {
        JSONObject mf = new JSONObject();

        for (String f : MINIMAL_FIELD_NAMES_STRING) {
            mf.put(f, "string");
        }
        for (String f : MINIMAL_FIELD_NAMES_INT) {
            mf.put(f, "int");
        }
        for (String f : MINIMAL_FIELD_NAMES_DOUBLE) {
            mf.put(f, "double");
        }
        // for now we are treating measurements as minimalFields (double)
        int i = 0;
        for (String mname : BulkImportUtil.getMeasurementValues()) {
            mf.put("Encounter.measurement" + i, "double");
            mf.put("Encounter." + mname, "double");
            mf.put("Encounter.measurement." + mname, "double");
            mf.put("Encounter.measurement" + i + ".samplingProtocol", "string");
            mf.put("Encounter." + mname + ".samplingProtocol", "string");
            mf.put("Encounter.measurement." + mname + ".samplingProtocol", "string");
            i++;
        }
        return mf;
    }

    // null returned means no synonyms
    public static List<List<String> > findSynonyms(Set<String> fieldNames) {
        if ((fieldNames == null) || (fieldNames.size() < 1)) return null;
        List<List<String> > found = new ArrayList<List<String> >();
        for (int i = 0; i < FIELD_NAME_SYNONYMS.length; i++) {
            found.add(new ArrayList<String>());
            for (int j = 0; j < FIELD_NAME_SYNONYMS[i].length; j++) {
                if (fieldNames.contains(FIELD_NAME_SYNONYMS[i][j]))
                    found.get(i).add(FIELD_NAME_SYNONYMS[i][j]);
            }
        }
        for (int i = FIELD_NAME_SYNONYMS.length - 1; i >= 0; i--) {
            // 1 or 0 matches means we dont complain
            if (found.get(i).size() < 2) found.remove(i);
        }
        if (found.size() < 1) return null;
        return found;
    }

    public static JSONArray fieldNameSynonymsJson() {
        return new JSONArray(FIELD_NAME_SYNONYMS);
    }

    // apparently measurements can be any of the following. :|  sigh
    // - Encounter.measurement0  [for valid int]
    // - Encounter.mname  [where "mname" is actual name of measurement]
    // - Encounter.measurement.mname
    // any of these can also be followed by ".samplingProtocol"
    public static boolean isMeasurementFieldName(String fieldName) {
        int offset = BulkImportUtil.findMeasurementOffset(fieldName);

        if (offset >= 0) return true;
        offset = BulkImportUtil.findMeasurementSamplingProtocolOffset(fieldName);
        if (offset >= 0) return true;
        return false;
    }

    public static boolean isLabeledKeywordFieldName(String fieldName) {
        return (BulkImportUtil.getLabeledKeywordOffset(fieldName) >= 0);
    }
}
