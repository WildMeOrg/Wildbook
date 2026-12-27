package org.ecocean;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joda.time.DateTime;

import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.StringUtils;
import org.ecocean.genetics.*;
import org.ecocean.media.MediaAsset;
import org.ecocean.security.Collaboration;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Membership;
import org.ecocean.social.Relationship;
import org.ecocean.social.SocialDataConflictException;
import org.ecocean.social.SocialUnit;
import org.json.JSONArray;

import java.text.DecimalFormat;

import java.math.BigInteger;
import org.datanucleus.api.rest.orgjson.JSONException;
import org.datanucleus.api.rest.orgjson.JSONObject;

/**
 * A <code>MarkedIndividual</code> object stores the complete <code>encounter</code> data for a single marked individual in a mark-recapture study.
 * <code>Encounters</code> are added to MarkedIndividual objects as multiple encounters are associated with known marked individuals.
 * <p/>
 *
 * @author Jason Holmberg
 * @version 2.0
 * @see Encounter, Shepherd
 */
public class MarkedIndividual extends Base implements java.io.Serializable {
    private String individualID = "";

    @Override public String opensearchIndexName() { return "individual"; }
    private MultiValue names;
    private static HashMap<Integer, String> NAMES_CACHE = new HashMap<Integer, String>(); // this is for searching
    private static HashMap<Integer, String> NAMES_KEY_CACHE = new HashMap<Integer, String>();

    private String alternateid;
    private String legacyIndividualID;

    // additional comments added by researchers
    private String comments = "None";

    // sex of the MarkedIndividual
    public final String DEFAULT_SEX = "unknown";
    private String sex = DEFAULT_SEX;

    private String genus = "";
    private String specificEpithet;

    // unused String that allows groups of MarkedIndividuals by optional parameters
    private String seriesCode = "None";

    // the default is what was previously returned by .getNickName(), not the actual val
    // these values are left for "historical record" even though adoptions are being sunset in issue 283
    public final String DEFAULT_NICKNAME = "Unassigned";
    private String nickName = "", nickNamer = "";

    // Vector of approved encounter objects added to this MarkedIndividual
    private Vector<Encounter> encounters = new Vector<Encounter>();
    // Vector of unapproved encounter objects added to this MarkedIndividual
    // private Vector unidentifiableEncounters = new Vector();

    // Vector of String filenames of additional files added to the MarkedIndividual
    private Vector dataFiles = new Vector();

    // number of encounters of this MarkedIndividual
    private int numberEncounters;

    // number of unapproved encounters (log) of this MarkedIndividual
    // private int numUnidentifiableEncounters;

    // number of locations for this MarkedIndividual
    private int numberLocations;

    // first sighting
    private String dateFirstIdentified;

    // points to thumbnail (usually of most recent encounter) - TODO: evaluate and remove if has been superceded by MediaAsset
    private String thumbnailUrl;

    // a Vector of Strings of email addresses to notify when this MarkedIndividual is modified
    private Vector interestedResearchers = new Vector();

    private String dateTimeCreated;
    private long version = System.currentTimeMillis();

    private String dateTimeLatestSighting;

    // FOR FAST QUERY PURPOSES ONLY - DO NOT MANUALLY SET
    private String localHaplotypeReflection;

    private String dynamicProperties;

    private String patterningCode;

    private int maxYearsBetweenResightings;

    private long timeOfBirth = 0;

    private long timeOfDeath = 0;

    public static final String NAMES_KEY_NICKNAME = "Nickname";
    public static final String NAMES_KEY_ALTERNATEID = "Alternate ID";
    public static final String NAMES_KEY_LEGACYINDIVIDUALID = "_legacyIndividualID_";

    public MarkedIndividual(String name, Encounter enc) {
        this();
        // this.individualID = individualID;
        this.addName(name);
        encounters.add(enc);
        // dataFiles = new Vector();
        numberEncounters = 1;
        if (enc.getSex() != null) {
            this.sex = enc.getSex();
        }
        // numUnidentifiableEncounters = 0;
        setTaxonomyFromEncounters();
        setSexFromEncounters();
        refreshDependentProperties();
        maxYearsBetweenResightings = 0;
    }

    // TODO: evaluate if this can be removed: empty constructor used by JDO Enhancer - DO NOT USE
    public MarkedIndividual() {
        this.individualID = Util.generateUUID();
    }

    public MarkedIndividual(Encounter enc) {
        this();
        addEncounter(enc);
        setTaxonomyFromEncounters();
        setSexFromEncounters();
        refreshDependentProperties();
    }

    // Retrieves the Individual Id.
    @Override public String getId() {
        return individualID;
    }

    // Sets the Individual Id.
    @Override public void setId(String id) {
        individualID = id;
        setVersion();
    }

    // this is "something to show" (by default)... it falls back to the id,
    // which is a uuid, but chops that to the first 8 char.  sorry-not-sorry?
    // note that if keyHint is null, default is used
    public String getDisplayName() {
        // System.out.println("[INFO]: Called MarkedIndividual.getDisplayName()");
        return getDisplayName(null);
    }

    public String getDisplayName(Object keyHint) {
        // System.out.println("[INFO]: Called MarkedIndividual.getDisplayName(keyHint)");
        return getDisplayName(keyHint, null, null);
    }

    public String getDisplayName(HttpServletRequest request) {
        // System.out.println("[INFO]: Called MarkedIndividual.getDisplayName(request)");
        return getDisplayName(null, request, null);
    }

    public String getDisplayName(HttpServletRequest request, Shepherd myShepherd) {
        // System.out.println("[INFO]: Called MarkedIndividual.getDisplayName(request,myShepherd)");
        return getDisplayName(null, request, myShepherd);
    }

    public String getDisplayName(Object keyHint, HttpServletRequest request, Shepherd myShepherd) {
        if (names == null) return null;
        // if you have a specific preferred context and have a request/shepherd, we look for that first
        if (request != null && request.getUserPrincipal() != null) {
            String context = ServletUtilities.getContext(request);
            // hopefully the call was able to provide an existing shepherd, but we have to make one if not
            Shepherd nameShepherd = null;
            boolean newShepherd = false;
            try {
                if (myShepherd == null) {
                    nameShepherd = new Shepherd(context);
                    nameShepherd.setAction("MarkedIndividual.getDisplayName()");
                    newShepherd = true;
                } else {
                    nameShepherd = myShepherd;
                }
                nameShepherd.beginDBTransaction();
                User user = AccessControl.getUser(request, nameShepherd);
                if (user != null) {
                    String projectContextId = user.getProjectIdForPreferredContext();
                    if (Util.stringExists(projectContextId)) {
                        Project project = nameShepherd.getProject(projectContextId);
                        if (project != null) {
                            return getDisplayName(project.getProjectIdPrefix());
                        }
                    }
                }
            } catch (Exception e) {
                if (nameShepherd != null) {
                    nameShepherd.rollbackAndClose();
                }
            } finally {
                if (newShepherd) nameShepherd.rollbackAndClose();
            }
        }
        List<String> nameVals = getNamesList(keyHint);
        // you have provided a specific key, will get a key specific return
        if (!Util.isEmpty(nameVals)) return nameVals.get(0);
        // fallback case: try using the default keyhint
        if (getNames() != null) {
            nameVals = getNames().getValuesDefault();
        }
        if (!Util.isEmpty(nameVals)) return nameVals.get(0);
        // second fallback: try using another nameKey
        List<String> keys = names.getSortedKeys();
        if (!Util.isEmpty(keys) && !keys.get(0).equals(keyHint)) { // need second check to disable infinite recursion
            return getDisplayName(keys.get(0));
        }
        return displayIndividualID();
    }

    public String getDefaultName() {
        return getName(MultiValue.DEFAULT_KEY_VALUE);
    }

    public String displayIndividualID() {
        if (Util.isUUID(individualID)) return individualID.substring(0, 8);
        else return individualID;
    }

    public static String getDisplayNameForEncounter(Shepherd myShepherd, String encId) {
        Encounter enc = myShepherd.getEncounter(encId);

        if (enc == null) return null;
        MarkedIndividual ind = enc.getIndividual();
        if (ind == null) return null;
        return ind.getDisplayName();
    }

    public static String getDisplayNameForID(Shepherd myShepherd, String indId) {
        MarkedIndividual ind = myShepherd.getMarkedIndividualQuiet(indId);

        if (ind == null) return null;
        return ind.getDisplayName();
    }

    // MultiValue has some subtleties to it!
    public void setNames(MultiValue mv) {
        names = mv;
        refreshNamesCache();
        setVersion();
    }

    public MultiValue getNames() {
        return names;
    }

    public List<String> getNameKeys() {
        if (names == null) return new ArrayList<String>();
        List<String> keys = names.getKeyList();
        return names.getKeyList();
    }

    public List<String> getNamesList(Object keyHint) {
        if (names == null) return null;
        return names.getValuesAsList(keyHint);
    }

    public List<String> getNamesList() {
        if (names == null) return null;
        return names.getValuesDefault();
    }

    public Set<String> getAllNamesList() {
        if (names == null) return null;
        return names.getAllValues();
    }

    public int numNames() {
        if (names == null) return 0;
        return names.size();
    }

    // mostly for data cleaning purposes
    // ignores legacyIndividualID bc we might wanna keep that
    public void unsetNames() {
        String legacy = getName(NAMES_KEY_LEGACYINDIVIDUALID);

        this.names = new MultiValue();
        if (Util.stringExists(legacy)) addName(NAMES_KEY_LEGACYINDIVIDUALID, legacy);
        setVersion();
    }

    // this adds to the default
    public void addName(String name) {
        if (names == null) names = new MultiValue();
        names.addValuesDefault(name);
        refreshNamesCache();
        setVersion();
    }

    public void addName(Object keyHint, String name) {
        if (names == null) names = new MultiValue();
        names.addValues(keyHint, name);
        refreshNamesCache();
        setVersion();
    }

    // adds a name and inserts a comment describing who, when, and (optionally) why that was done
    public void addNameAndComment(Object keyHint, String name, User user, String message) {
        String timeStamp = new SimpleDateFormat("yyyy.MM.dd.HH.mm").format(new Date());
        String nameStr = "(" + keyHint.toString() + ": " + name + ")";
        String commentPrefix = "On " + timeStamp + " " + user.getDisplayName() + " added name " +
            nameStr;
        // empty message means we just have the timestamp, name, and user
        String fullComment = (message != null) ? (commentPrefix + ": " + message) : commentPrefix;

        fullComment += "<br>"; // formatting
        this.addName(keyHint, name);
        this.addComments(fullComment);
    }

    public void addNameAndComment(Object keyHint, String name, User user) {
        addNameAndComment(keyHint, name, user, null);
    }

    public void addNameByKey(String key, String value) {
        if (names == null) names = new MultiValue();
        names.addValuesByKey(key, value);
        refreshNamesCache();
        setVersion();
    }

    public boolean hasName(String value) {
        return (names != null && names.hasValue(value));
    }

    public boolean hasNameSubstring(String value) {
        return (names != null && names.hasValueSubstring(value));
    }

    public boolean hasNameKey(String query) {
        boolean returnVal = false;

        if (this.getNameKeys() != null && this.getNameKeys().contains(query)) {
            returnVal = true;
        }
        return returnVal;
    }

    public String getFirstMatchingName(String query) {
        // System.out.println("entered getFirstMatchingName. Query is: " + query);
        String returnVal = "";

        if (NAMES_CACHE == null) return returnVal;
        if (query == null) return returnVal;
        int tracker = 0;
        for (Integer nid : NAMES_CACHE.keySet()) {
            if (NAMES_CACHE.get(nid).matches(query.toLowerCase()) && tracker < 1) {
                returnVal = NAMES_CACHE.get(nid);
                return returnVal;
                // System.out.println("tracker is: " + tracker);
            }
        }
        return returnVal;
    }

    // this should be run once, as it will set (default key) values based on old field values
    // see, e.g.  appadmin/migrateMarkedIndividualNames.jsp
    public MultiValue setNamesFromLegacy() {
        if (names == null) names = new MultiValue();
        // save the old individualID
        if (Util.shouldReplace(individualID, legacyIndividualID)) {
            setLegacyIndividualID(individualID);
        }
        if (Util.stringExists(getLegacyIndividualID())) {
            names.addValuesDefault(getLegacyIndividualID());
        }
        // use old individualID as default name moving forward
        // add nickname and alternateID to names list (labelled), but not default list
        if (Util.stringExists(nickName)) {
            names.addValuesByKey(NAMES_KEY_NICKNAME, nickName);
        }
        // note: alternateids seems to sometimes (looking at you flukebook) contain "keys" of their own, e.g. "IFAW:fluffy"
        // in some perfect world this would be used as own keys.  :(
        if (Util.stringExists(alternateid)) {
            String[] part = alternateid.split("\\s*[;,]\\s*");
            for (int i = 0; i < part.length; i++) {
                names.addValuesByKey(NAMES_KEY_ALTERNATEID, part[i]);
            }
        }
        setVersion();
        return names;
    }

    // NOTE:  this is a little wonky in that it incorporates SQL.  deal with it.
    // you can pass null for keyHint to get default only
    public static List<String> allNamesValues(Shepherd myShepherd, Object keyHint) {
        Set<String> keys = MultiValue.generateKeys(keyHint);
        List<String> rtn = new ArrayList<String>();

        if (keys.size() < 1) return rtn;
        List<String> keysList = new ArrayList<String>(keys); // we want a list to use .replaceAll
        keysList.replaceAll(s -> s.replaceAll("'", "''"));
        keysList.replaceAll(s -> s.replaceAll("_", "\\_"));
        keysList.replaceAll(s -> s.replaceAll(":", "_"));
        String sql =
            "SELECT DISTINCT(\"ID_OID\") AS \"ID\" FROM \"MULTIVALUE_VALUES\" JOIN \"MARKEDINDIVIDUAL\" ON (\"NAMES_ID_OID\" = \"ID_OID\") WHERE \"KEY\" LIKE '"
            + StringUtils.join(keysList, "' OR \"KEY\" LIKE '") + "'";
        System.out.println("MarkedIndividual.allNamesValues() sql->[" + sql + "]");
        Query q = myShepherd.getPM().newQuery("javax.jdo.query.SQL", sql);
        q.setClass(MultiValue.class);
        List<MultiValue> mvs = (List<MultiValue>)q.execute();
        for (MultiValue mv : mvs) {
            List<String> vals = mv.getValuesByKeys(keys);
            vals.removeAll(rtn); // weed out duplicates
            rtn.addAll(vals);
        }
        q.closeAll();
        return rtn;
    }

    public void addIncrementalProjectId(Project project) {
        if (project != null) {
            if (!hasNameKey(project.getProjectIdPrefix())) {
                int nextIncrement = project.getNextIndividualIdIncrement();
                try {
                    addNameByKey(project.getProjectIdPrefix(),
                        project.getNextIncrementalIndividualId());
                    project.getNextIncrementalIndividualIdAndAdvance();
                } catch (Exception e) {
                    if (nextIncrement < project.getNextIndividualIdIncrement()) {
                        project.adjustIncrementalIndividualId(-1);
                    }
                    e.printStackTrace();
                }
            } else {
                System.out.println("[ERROR]: Project Id not added to Individual " + getId() +
                    ". Individual already has an Id from project " + project.getProjectIdPrefix() +
                    ".");
            }
            setVersion();
        } else {
            System.out.println(
                "[WARN]: Passed a null project to MarkedIndividual.addIncrementalProjectId() on " +
                getDisplayName() + ".");
        }
    }

    // Adds a new encounter to this MarkedIndividual.
    /** Enqueue a (deep) reindex of this individual — refreshes the individual + its member
     *  encounters. Honors skipAutoIndexing so bulk import / deserialization don't storm. */
    public void enqueueAclReindex() {
        if (this.getSkipAutoIndexing() || OpenSearch.skipAutoIndexing()) return;
        try {
            // Deferred while this object's transaction is open -- see Encounter.enqueueAclReindex().
            IndexingManager.addPendingEntry(javax.jdo.JDOHelper.getPersistenceManager(this), this,
                false);
        } catch (Exception ex) {
            System.out.println("MarkedIndividual.enqueueAclReindex failed for " + this.getId() + ": " + ex);
        }
    }

    public boolean addEncounter(Encounter newEncounter) {
        // get and therefore set the haplotype if necessary
        getHaplotype();

        boolean isNew = true;
        for (int i = 0; i < encounters.size(); i++) {
            Encounter tempEnc = (Encounter)encounters.get(i);
            if (tempEnc.getEncounterNumber().equals(newEncounter.getEncounterNumber())) {
                isNew = false;
            }
        }
        // prevent duplicate addition of encounters
        if (isNew) {
            encounters.add(newEncounter);
            numberEncounters++;
            refreshDependentProperties();
            setVersion();
            // membership change: the joining encounter's ACL must reflect this individual.
            // Deep-reindexing the encounter also refreshes this individual + its annotations.
            // Also reindex THIS individual directly: callers (AnnotationEdit, IBEISIA) do not set
            // newEncounter.individual = this, so newEncounter.opensearchIndexDeep() would refresh a
            // different (or null) individual, leaving this individual's ACL stale.
            this.enqueueAclReindex();
            if (newEncounter != null) newEncounter.enqueueAclReindex();
        }
        setTaxonomyFromEncounters(); // will only set if has no value
        setSexFromEncounters(); // likewise
        return isNew;
    }

    public boolean addEncounterNoCommit(Encounter newEncounter) {
        // get and therefore set the haplotype if necessary
        getHaplotype();

        boolean isNew = true;
        for (int i = 0; i < encounters.size(); i++) {
            Encounter tempEnc = (Encounter)encounters.get(i);
            if (tempEnc.getEncounterNumber().equals(newEncounter.getEncounterNumber())) {
                isNew = false;
            }
        }
        // prevent duplicate addition of encounters
        if (isNew) {
            encounters.add(newEncounter);
            numberEncounters++;
            refreshDependentProperties();
            setVersion();
        }
        return isNew;
    }

    // Removes an encounter from this MarkedIndividual.
    public boolean removeEncounter(Encounter getRidOfMe) {
        numberEncounters--;
        boolean changed = false;
        for (int i = 0; i < encounters.size(); i++) {
            Encounter tempEnc = (Encounter)encounters.get(i);
            if (tempEnc.getEncounterNumber().equals(getRidOfMe.getEncounterNumber())) {
                encounters.remove(i);
                i--;
                changed = true;
            }
        }
        refreshDependentProperties();

        // reset haplotype
        localHaplotypeReflection = null;
        getHaplotype();

        setVersion();
        // membership change: refresh this individual (drops the departed encounter from its ACL)
        // and the departed encounter itself (its individual link is now gone).
        this.enqueueAclReindex();
        if (getRidOfMe != null) getRidOfMe.enqueueAclReindex();
        return changed;
    }

    // Returns the total number of submitted encounters for this MarkedIndividual
    public int totalEncounters() {
        return encounters.size();
    }

    public int refreshNumberEncounters() {
        this.numberEncounters = 0;
        if (encounters != null) this.numberEncounters = encounters.size();
        return this.numberEncounters;
    }

    public boolean pruneIfNeeded(Shepherd myShepherd) {
        if (this.numEncounters() > 0) return false;
        System.out.println("[INFO] pruneIfNeeded() deleting " + this);
        this.removeFromNamesCache(); // so name no longer appears in auto-complete
        this.removeFromAllSocialUnits(myShepherd);
        // this also removes from opensearch index
        myShepherd.throwAwayMarkedIndividual(this);
        return true;
    }

    // we would not need this if foreign key constraints were the way they should be
    public void removeFromAllSocialUnits(Shepherd myShepherd) {
        for (SocialUnit unit : myShepherd.getAllSocialUnitsForMarkedIndividual(this)) {
            boolean success = unit.removeMember(this, myShepherd);
            System.out.println("[INFO] removeFromAllSocialUnits() on " + this + " for " + unit +
                ": success=" + success);
        }
    }

    public String getDateFirstIdentified() {
        return this.dateFirstIdentified;
    }

    public String refreshDateFirstIdentified() {
        Encounter[] sorted = this.getDateSortedEncounters();

        if (sorted.length < 1) return null;
        Encounter first = sorted[sorted.length - 1];
        if (first.getYear() < 1) return null;
        String d = new Integer(first.getYear()).toString();
        if (first.getMonth() > 0) d = new Integer(first.getMonth()).toString() + "/" + d;
        this.dateFirstIdentified = d;
        setVersion();
        return d;
    }

    public String refreshDateLastestSighting() {
        Encounter[] sorted = this.getDateSortedEncounters();

        if (sorted.length < 1) return null;
        Encounter last = sorted[0];
        if (last.getYear() < 1) return null;
        this.dateTimeLatestSighting = last.getDate();
        setVersion();
        return last.getDate();
    }

    public String getThumbnailUrl() {
        return thumbnailUrl;
    }

    public String refreshThumbnailUrl(Shepherd myShepherd, HttpServletRequest req)
    throws org.datanucleus.api.rest.orgjson.JSONException {
        org.datanucleus.api.rest.orgjson.JSONObject thumbJson = getExemplarThumbnail(myShepherd,
            req);
        String thumbUrl = thumbJson.optString("url", null);
        if (Util.stringExists(thumbUrl)) this.thumbnailUrl = thumbUrl;
        return thumbUrl;
    }

    public Vector returnEncountersWithGPSData(HttpServletRequest request) {
        return returnEncountersWithGPSData(false, false, "context0", request);
    }

    public Vector returnEncountersWithGPSData(boolean useLocales, boolean reverseOrder,
        String context, HttpServletRequest request) {
        Vector haveData = new Vector();
        Encounter[] myEncs = getDateSortedEncounters(reverseOrder);

        for (int c = 0; c < myEncs.length; c++) {
            String catalogNumber = "";
            try {
                Encounter temp = myEncs[c];
                if (temp != null) catalogNumber = temp.getCatalogNumber();
                if ((temp.getDWCDecimalLatitude() != null) &&
                    (temp.getDWCDecimalLongitude() != null)) {
                    if (ServletUtilities.isUserAuthorizedForEncounter(temp, request))
                        haveData.add(temp);
                } else if (useLocales && (temp.getLocationID() != null) &&
                    (LocationID.getLatitude(temp.getLocationID(),
                    LocationID.getLocationIDStructure()) != null) &&
                    LocationID.getLongitude(temp.getLocationID(),
                    LocationID.getLocationIDStructure()) != null) {
                    if (ServletUtilities.isUserAuthorizedForEncounter(temp, request))
                        haveData.add(temp);
                }
            } catch (Exception e) {
                System.out.println(
                    "Hit exception in MarkedIndividual.returnEncountersWithGPSData for Encounter: "
                    + catalogNumber);
                e.printStackTrace();
            }
        }
        return haveData;
    }

    public boolean isDeceased() {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getLivingStatus() != null) && temp.getLivingStatus().equals("dead")) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInYear(int year) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.getYear() == year) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInYear(int year, String locCode) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() == year) && (temp.getLocationCode().startsWith(locCode))) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInYearLeftTagsOnly(int year, String locCode) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() == year) && (temp.getLocationCode().startsWith(locCode)) &&
                (temp.getNumSpots() > 0)) {
                return true;
            }
        }
        return false;
    }

    // TODO: evaluate and remove if deprecated
    public double averageLengthInYear(int year) {
        int numLengths = 0;
        double total = 0;
        double avg = 0;

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() == year) &&
                ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0))) {
                total += temp.getSize();
                numLengths++;
            }
        }
        if (numLengths > 0) {
            avg = total / numLengths;
        }
        return avg;
    }

    // TODO: evaluate and remove if deprecated
    public double averageMeasuredLengthInYear(int year, boolean allowGuideGuess) {
        int numLengths = 0;
        double total = 0;
        double avg = 0;

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.getYear() == year) {
                if ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0)) {
                    if ((temp.getSizeGuess().equals("directly measured")) ||
                        ((allowGuideGuess) &&
                        (temp.getSizeGuess().equals("guide/researcher's guess")))) {
                        total += temp.getSize();
                        numLengths++;
                    }
                }
            }
        }
        if (numLengths > 0) {
            avg = total / numLengths;
        }
        return avg;
    }

    // use the index identifier, not the full name of the keyword
    public boolean isDescribedByPhotoKeyword(Keyword word) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.hasKeyword(word)) { return true; }
        }
        return false;
    }

    public boolean wasSightedInMonth(int year, int month) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() == year) && (temp.getMonth() == month)) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInPeriod(int m_startYear, int m_startMonth, int m_endYear,
        int m_endMonth) {
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int startYear = m_startYear;
        int startMonth = m_startMonth;
        GregorianCalendar gcMin = new GregorianCalendar(startYear, startMonth, 1);
        GregorianCalendar gcMax = new GregorianCalendar(endYear, endMonth, 31);
        gcMax.set(java.util.Calendar.HOUR_OF_DAY, 23);
        gcMax.set(java.util.Calendar.MINUTE, 59);
        gcMax.set(java.util.Calendar.SECOND, 59);

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getDateInMilliseconds() != null) &&
                (temp.getDateInMilliseconds() >= gcMin.getTimeInMillis()) &&
                (temp.getDateInMilliseconds() <= gcMax.getTimeInMillis())) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInPeriod(int m_startYear, int m_startMonth, int m_startDay,
        int m_endYear, int m_endMonth, int m_endDay, String locCode) {
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int endDay = m_endDay;
        int startYear = m_startYear;
        int startMonth = m_startMonth;
        int startDay = m_startDay;
        GregorianCalendar gcMin = new GregorianCalendar(startYear, startMonth, startDay);
        GregorianCalendar gcMax = new GregorianCalendar(endYear, endMonth, endDay);
        gcMax.set(java.util.Calendar.HOUR_OF_DAY, 23);
        gcMax.set(java.util.Calendar.MINUTE, 59);
        gcMax.set(java.util.Calendar.SECOND, 59);

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getLocationID() != null) && (!temp.getLocationID().trim().equals("")) &&
                (temp.getLocationID().trim().equals(locCode))) {
                if ((temp.getDateInMilliseconds() != null) &&
                    (temp.getDateInMilliseconds() >= gcMin.getTimeInMillis()) &&
                    (temp.getDateInMilliseconds() <= gcMax.getTimeInMillis())) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean wasSightedInPeriod(int m_startYear, int m_startMonth, int m_startDay,
        int m_endYear, int m_endMonth, int m_endDay) {
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int endDay = m_endDay;
        int startYear = m_startYear;
        int startMonth = m_startMonth;
        int startDay = m_startDay;
        GregorianCalendar gcMin = new GregorianCalendar(startYear, startMonth, startDay);
        GregorianCalendar gcMax = new GregorianCalendar(endYear, endMonth, endDay);
        gcMax.set(java.util.Calendar.HOUR_OF_DAY, 23);
        gcMax.set(java.util.Calendar.MINUTE, 59);
        gcMax.set(java.util.Calendar.SECOND, 59);

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getDateInMilliseconds() != null) &&
                (temp.getDateInMilliseconds() >= gcMin.getTimeInMillis()) &&
                (temp.getDateInMilliseconds() <= gcMax.getTimeInMillis())) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedInPeriodLeftOnly(int m_startYear, int m_startMonth, int m_endYear,
        int m_endMonth) {
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int startYear = m_startYear;
        int startMonth = m_startMonth;
        GregorianCalendar gcMin = new GregorianCalendar(startYear, startMonth, 1);
        GregorianCalendar gcMax = new GregorianCalendar(endYear, endMonth, 31);
        gcMax.set(java.util.Calendar.HOUR_OF_DAY, 23);
        gcMax.set(java.util.Calendar.MINUTE, 59);
        gcMax.set(java.util.Calendar.SECOND, 59);

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getDateInMilliseconds() != null) &&
                (temp.getDateInMilliseconds() >= gcMin.getTimeInMillis()) &&
                (temp.getDateInMilliseconds() <= gcMax.getTimeInMillis()) &&
                (temp.getNumSpots() > 0)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the user-input name of the MarkedIndividual, which is also used as an Index in the FastObjects database
     *
     * @return the name of the MarkedIndividual as a String
     */
    public String getName() {
        System.out.println("INFO: MarkedIndividual.getName() now is alias for .getDisplayName()");
        return getDisplayName();
    }

    public String getName(Object keyHint) {
        if (names == null) return null;
        return names.getValue(keyHint);
    }

    // TODO: evaluate and remove if deprecated:  ##DEPRECATED #509 - Base class getId() method
    public String getIndividualID() {
        return individualID;
    }

    public String getNickName() {
        if (names == null) return null;
        List<String> many = names.getValuesByKey(NAMES_KEY_NICKNAME);
        if ((many == null) || (many.size() < 1)) return null; // "should" only have 0 or 1 nickname
        return many.get(0);
    }

    public String getAlternateID() {
        return alternateid;
    }

    public void setNickName(String newName) {
        this.addNameByKey(NAMES_KEY_NICKNAME, newName);
    }

    // setter removed by issue 283 (adoption retirement)
    public String getNickNamer() {
        if (nickNamer != null) {
            return nickNamer;
        } else {
            return "Unknown";
        }
    }

    public void setName(String newName) {
        this.addName(newName);
    }

    public void setLegacyIndividualID(String id) {
        legacyIndividualID = id;
    }

    public String getLegacyIndividualID() {
        return legacyIndividualID;
    }

    // TODO: evaluate and remove if deprecated:  ##DEPRECATED #509 - Base class getId() method
    public void setIndividualID(String id) {
        individualID = id;
        setVersion();
    }

    public void setAlternateID(String alt) {
        System.out.println(
            "WARNING: indiv.setAlternateID() is depricated, please consider modifying .names according to a hint/context");
        this.addNameByKey(NAMES_KEY_ALTERNATEID, alt);
        setVersion();
    }

    // Returns the specified encounter, where the encounter numbers range from 0 to n-1, where n is the total number of encounters stored for this MarkedIndividual.
    public Encounter getEncounter(int i) {
        return (Encounter)encounters.get(i);
    }

    public int numEncounters() {
        if (encounters == null) return 0;
        return encounters.size();
    }

    // Returns the complete Vector of stored encounters for this MarkedIndividual.
    public Vector<Encounter> getEncounters() {
        return encounters;
    }

    public int getNumEncounters() {
        if (encounters == null) return 0;
        return encounters.size();
    }

    public List<Encounter> getEncounterList() {
        List<Encounter> encs = new ArrayList<Encounter>();

        for (Object obj : encounters) {
            encs.add((Encounter)obj);
        }
        return encs;
    }

    // you can choose the order of the EncounterDateComparator
    public Encounter[] getDateSortedEncounters(boolean reverse) {
        Vector final_encs = new Vector();

        if (encounters != null) {
            for (int c = 0; c < encounters.size(); c++) {
                Encounter temp = (Encounter)encounters.get(c);
                final_encs.add(temp);
            }
        }
        int finalNum = final_encs.size();
        Encounter[] encs2 = new Encounter[finalNum];
        for (int q = 0; q < finalNum; q++) {
            encs2[q] = (Encounter)final_encs.get(q);
        }
        EncounterDateComparator dc = new EncounterDateComparator(reverse);
        Arrays.sort(encs2, dc);
        return encs2;
    }

    public Encounter[] getDateSortedEncounters(int limit) {
        return (getDateSortedEncounters(false, limit));
    }

    // for the scenario where you don't have permission to view this, but you'd like to
    public String getAnEncounterOwner() {
        for (Encounter enc : encounters) {
            if (Util.stringExists(enc.getAssignedUsername())) return enc.getAssignedUsername();
        }
        return null;
    }

    public Encounter[] getDateSortedEncounters(boolean reverse, int limit) {
        Encounter[] allEncs = getDateSortedEncounters(reverse);

        return (Arrays.copyOfRange(allEncs, 0, Math.min(limit, allEncs.length)));
    }

    public static String getWebUrl(String individualID, HttpServletRequest req) {
        return (CommonConfiguration.getServerURL(req) + "/individuals.jsp?number=" + individualID);
    }

    public String getWebUrl(HttpServletRequest req) {
        return getWebUrl(this.getIndividualID(), req);
    }

    // sorted with the most recent first
    public Encounter[] getDateSortedEncounters() { return getDateSortedEncounters(false); }

    // Returns any additional, general comments recorded for this MarkedIndividual as a whole.
    @Override public String getComments() {
        if (comments != null) {
            return comments;
        } else {
            return "None";
        }
    }

    // Adds any general comments recorded for this MarkedIndividual as a whole.
    @Override public void addComments(String newComments) {
        System.out.println("addComments called. oldComments=" + comments + " and new comments = " +
            newComments);
        if (Util.stringExists(comments)) {
            comments += newComments;
        } else {
            comments = newComments;
        }
        setVersion();
    }

    // Sets any additional, general comments recorded for this MarkedIndividual as a whole.
    @Override public void setComments(String comments) {
        this.comments = comments;
        setVersion();
    }

    // Returns the complete Vector of stored satellite tag data files for this MarkedIndividual.
    public Vector getDataFiles() {
        return dataFiles;
    }

    // Returns the sex of this MarkedIndividual.
    public String getSex() {
        return sex;
    }

    // Sets the sex of this MarkedIndividual.
    public void setSex(String newSex) {
        if (newSex != null) { sex = newSex; } else { sex = null; }
        setVersion();
    }

    public boolean hasSex() {
        String thisSex = getSex();

        return (thisSex != null && !thisSex.equals(DEFAULT_SEX));
    }

    public String getGenus() {
        return genus;
    }

    public void setGenus(String newGenus) {
        genus = newGenus;
        setVersion();
    }

    public String getSpecificEpithet() {
        return specificEpithet;
    }

    public void setSpecificEpithet(String newEpithet) {
        specificEpithet = newEpithet;
        setVersion();
    }

    public void setTaxonomyString(String tax) {
        if (tax == null) return;
        String[] parts = tax.split(" ");
        if (parts.length < 2) {
            setSpecificEpithet(tax);
        } else {
            setGenus(parts[0]);
            String ep = parts[1];
            for (int i = 2; i < parts.length; i++) {
                ep += " " + parts[i];
            }
            setSpecificEpithet(ep);
        }
    }

    public String getTaxonomyString() {
        return Util.taxonomyString(getGenus(), getSpecificEpithet());
    }

    /// this is really only for when dont have a value set; i.e. it should not be run after set on the instance;
    /// therefore we dont allow that unless you pass boolean true to force it
    // The "already has a value" test must not be a null test: genus defaults to the empty string, which
    // getTaxonomyString() reports as no taxonomy at all, so a null test made this method a no-op for
    // every individual built from an encounter (issue #1113).
    public String setTaxonomyFromEncounters(boolean force) {
        if (!force && !hasNoTaxonomyOfItsOwn()) return getTaxonomyString();
        String[] derived = unanimousTaxonomyFromEncounters(getEncounters());
        // never trade a taxonomy we have for one we could not derive
        if (derived == null) return getTaxonomyString();
        if (Util.taxonomyString(derived[0], derived[1]).equals(getTaxonomyString()))
            return getTaxonomyString();
        // set the parts, not the assembled string: setTaxonomyString() reads a lone word as the
        // specific epithet, which would turn a genus-only derivation into an epithet-only individual
        setGenus(derived[0]);
        setSpecificEpithet(derived[1]);
        return getTaxonomyString();
    }

    /**
     * The taxonomy the encounters of an individual agree on, as { genus, specificEpithet } -- either
     * part may be null -- or null when they state no taxonomy at all or disagree about one.
     *
     * Genus and specific epithet are judged separately, so a sighting identified only to genus does not
     * contradict one identified to species (case and surrounding whitespace are ignored). Any real
     * disagreement derives nothing, including a subspecies against the species it belongs to: that is a
     * different identification, not a refinement of one.
     *
     * The pair returned is always the one a single encounter states. Pairing one sighting's genus with
     * another sighting's epithet would assert a species nobody recorded.
     */
    public static String[] unanimousTaxonomyFromEncounters(Collection<Encounter> encs) {
        Set<String> genera = new HashSet<String>();
        Set<String> epithets = new HashSet<String>();
        String[] best = null;

        if (encs == null) return null;
        for (Encounter enc : encs) {
            String[] stated = statedTaxonomy(enc);
            if (stated == null) continue;
            if (stated[0] != null) genera.add(stated[0].toLowerCase(Locale.ROOT));
            if (stated[1] != null) epithets.add(stated[1].toLowerCase(Locale.ROOT));
            if ((genera.size() > 1) || (epithets.size() > 1)) return null;
            if (isBetterTaxonomy(stated, best)) best = stated;
        }
        return best;
    }

    /**
     * Whether this individual has no taxonomy of its own -- what the header quicksearch and the
     * individual search results show as a blank species, and what the encounters are then asked for.
     * Padded placeholders count as blank: getTaxonomyString() defers to Util.stringExists(), which
     * compares against "unknown"/"none" before trimming and so reports " unknown " as a real value.
     */
    public boolean hasNoTaxonomyOfItsOwn() {
        return (statedTaxonomyPart(getGenus()) == null) &&
               (statedTaxonomyPart(getSpecificEpithet()) == null);
    }

    // what an encounter states about its animal, as { genus, specificEpithet } with anything unstated
    // (empty, whitespace, "unknown", "none") left null, or null when it states neither
    private static String[] statedTaxonomy(Encounter enc) {
        if (enc == null) return null;
        String genus = statedTaxonomyPart(enc.getGenus());
        String epithet = statedTaxonomyPart(enc.getSpecificEpithet());
        if ((genus == null) && (epithet == null)) return null;
        return new String[] { genus, epithet };
    }

    // trim before asking stringExists(): it compares against "none"/"unknown" untrimmed, so it would
    // otherwise accept " unknown " as an identification and let a placeholder be treated as data
    private static String statedTaxonomyPart(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return Util.stringExists(trimmed) ? trimmed : null;
    }

    // Which of two encounters' identifications to carry: the more completely identified one, and
    // failing that the lower-sorting values, so the answer never depends on the order the encounters
    // come in. Any two candidates that reach here state the same taxonomy, differing only in how much
    // of it they fill in and in capitalization.
    private static boolean isBetterTaxonomy(String[] stated, String[] best) {
        if (best == null) return true;
        int rank = taxonomyRank(stated) - taxonomyRank(best);
        if (rank != 0) return rank > 0;
        int cmp = compareTaxonomyPart(stated[0], best[0]);
        if (cmp != 0) return cmp < 0;
        return compareTaxonomyPart(stated[1], best[1]) < 0;
    }

    // both parts beats a genus alone beats a stray epithet with no genus to attach it to
    private static int taxonomyRank(String[] stated) {
        if ((stated[0] != null) && (stated[1] != null)) return 2;
        return (stated[0] != null) ? 1 : 0;
    }

    private static int compareTaxonomyPart(String a, String b) {
        if (a == null) return (b == null) ? 0 : 1;
        if (b == null) return -1;
        return a.compareTo(b);
    }

    /**
     * Every distinct taxonomy held by the encounters of an individual, for reporting what a set of
     * encounters that could not agree actually says. More than one value here is not necessarily a
     * disagreement -- unanimousTaxonomyFromEncounters() compares the parts, so "Delphinus" and
     * "Delphinus delphis" agree -- so read this alongside it rather than on its own.
     */
    public static Set<String> distinctTaxonomiesFromEncounters(Collection<Encounter> encs) {
        Set<String> found = new LinkedHashSet<String>();

        if (encs == null) return found;
        for (Encounter enc : encs) {
            String tax = encounterTaxonomy(enc);
            if (tax != null) found.add(tax);
        }
        return found;
    }

    // what an encounter contributes to its individual's taxonomy: the same value individuals.jsp
    // already displays for it, so a genus-only sighting counts and "unknown" does not
    private static String encounterTaxonomy(Encounter enc) {
        if (enc == null) return null;
        return Util.taxonomyString(enc.getGenus(), enc.getSpecificEpithet());
    }

    public String setTaxonomyFromEncounters() {
        return setTaxonomyFromEncounters(false);
    }

    public static final String TAXONOMY_BACKFILL_CURSOR = "INDIVIDUAL_TAXONOMY_BACKFILL_CURSOR";
    private static final int TAXONOMY_BACKFILL_DEFAULT_BATCH_SIZE = 100;
    // a run stays small enough to keep one short transaction and to not flood the indexing queue
    private static final int TAXONOMY_BACKFILL_MAX_BATCH_SIZE = 1000;

    static int backfillBatchSize(int requested) {
        if (requested < 1) return TAXONOMY_BACKFILL_DEFAULT_BATCH_SIZE;
        return Math.min(requested, TAXONOMY_BACKFILL_MAX_BATCH_SIZE);
    }

    // Selects what hasNoTaxonomyOfItsOwn() calls blank, and must keep agreeing with it: a row this
    // misses is one the backfill can never reach, and one it selects that Java then considers
    // non-blank is a wasted slot in the batch. Hence the regex rather than btrim(), which strips
    // spaces but not the tabs and newlines String.trim() removes.
    //
    // Walks by ascending id from a cursor: the individuals we cannot fix (no source taxonomy, or
    // encounters that disagree) stay in the candidate set, so a run without a cursor would keep
    // re-examining them and never reach the rest of the table.
    static String backfillTaxonomySql(int batchSize) {
        return "SELECT \"INDIVIDUALID\" FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" > ?"
               + " AND " + blankTaxonomyPartSql("GENUS")
               + " AND " + blankTaxonomyPartSql("SPECIFICEPITHET")
               + " ORDER BY \"INDIVIDUALID\" LIMIT " + batchSize;
    }

    // Deliberately a superset of hasNoTaxonomyOfItsOwn(): the two only have to agree on which rows are
    // worth loading, and the errors are not symmetric. A row this predicate misses is one the backfill
    // can never reach, while one it offers that Java then judges non-blank costs a slot in the batch and
    // nothing else. So it strips every space and control character instead of trying to reproduce
    // exactly what String.trim() removes, and Java has the final say per row.
    //
    // The pattern is bound as a query parameter, never written into the SQL text: DataNucleus
    // scans the whole SQL string for :name tokens without respecting string literals, so the
    // POSIX classes ([:space:] etc) would be misparsed as named parameters. Binding also delivers
    // the pattern to the regex engine byte-for-byte, so it owes nothing to
    // standard_conforming_strings the way a backslash in a literal would.
    static final String TAXONOMY_BACKFILL_BLANK_REGEX = "[[:space:][:cntrl:]]";

    private static String blankTaxonomyPartSql(String column) {
        return "COALESCE(lower(regexp_replace(\"" + column +
               "\", ?, '', 'g')), '') IN ('', 'none', 'unknown')";
    }

    /**
     * Gives individuals with no taxonomy of their own the taxonomy their encounters agree on -- the
     * inheritance that setTaxonomyFromEncounters() should have done when they were created but did
     * not (issue #1113), which is why the header quicksearch shows a blank species for them.
     *
     * Reports rather than guesses: an individual whose encounters were identified as different
     * animals is listed under "conflicts" and left alone, which doubles as a data-quality report.
     *
     * Reads (and, when committing, advances) a stored cursor so repeated runs walk the whole table;
     * a run that finds no candidates clears the cursor, so the next one reports afresh. Writing a
     * taxonomy bumps the individual's version, so the OpenSearch reconciler picks it up even if the
     * postStore indexing queue is suppressed at the time.
     *
     * Dry by default: pass commit=true to write.
     */
    public static org.json.JSONObject backfillTaxonomyFromEncounters(Shepherd myShepherd,
        String startId, int batchSize, boolean commit) {
        batchSize = backfillBatchSize(batchSize);
        if (startId == null) startId = SystemValue.getString(myShepherd, TAXONOMY_BACKFILL_CURSOR);
        if (startId == null) startId = "";
        Query query = myShepherd.getPM().newQuery("javax.jdo.query.SQL",
            backfillTaxonomySql(batchSize));
        query.setClass(MarkedIndividual.class);
        List<MarkedIndividual> candidates = null;
        try {
            candidates = new ArrayList<MarkedIndividual>(
                (Collection<MarkedIndividual>)query.executeWithArray(startId,
                TAXONOMY_BACKFILL_BLANK_REGEX, TAXONOMY_BACKFILL_BLANK_REGEX));
        } finally {
            query.closeAll();
        }
        org.json.JSONObject updates = new org.json.JSONObject();
        org.json.JSONObject conflicts = new org.json.JSONObject();
        int noSource = 0;
        int hasStoredTaxonomy = 0;
        String lastId = null;
        for (MarkedIndividual indiv : candidates) {
            lastId = indiv.getId();
            // the sql filter should agree with this, but this is the authoritative test
            if (!indiv.hasNoTaxonomyOfItsOwn()) {
                hasStoredTaxonomy++;
                continue;
            }
            String[] derived = unanimousTaxonomyFromEncounters(indiv.getEncounters());
            if (derived == null) {
                Set<String> disagreement = distinctTaxonomiesFromEncounters(indiv.getEncounters());
                if (disagreement.isEmpty()) {
                    noSource++;
                } else {
                    conflicts.put(indiv.getId(), new org.json.JSONArray(disagreement));
                }
                continue;
            }
            updates.put(indiv.getId(), Util.taxonomyString(derived[0], derived[1]));
            if (commit) {
                indiv.setGenus(derived[0]);
                indiv.setSpecificEpithet(derived[1]);
            }
        }
        boolean finished = candidates.isEmpty();
        if (commit) SystemValue.set(myShepherd, TAXONOMY_BACKFILL_CURSOR, finished ? null : lastId);
        org.json.JSONObject rtn = new org.json.JSONObject();
        rtn.put("_batchSize", batchSize);
        rtn.put("_commit", commit);
        rtn.put("_startId", startId);
        rtn.put("_lastId", lastId);
        rtn.put("_finished", finished);
        rtn.put("_examined", candidates.size());
        rtn.put("_updated", updates.length());
        rtn.put("_noTaxonomyOnEncounters", noSource);
        rtn.put("_conflicted", conflicts.length());
        rtn.put("_skippedHasStoredTaxonomy", hasStoredTaxonomy);
        rtn.put("updates", updates);
        rtn.put("conflicts", conflicts);
        System.out.println("MarkedIndividual.backfillTaxonomyFromEncounters: " + rtn);
        return rtn;
    }

    // similar to above
    public String setSexFromEncounters(boolean force) {
        if (!force && (sex != null) && !sex.equals("unknown")) return getSex();
        if ((encounters == null) || (encounters.size() < 1)) return getSex();
        for (Encounter enc : encounters) {
            if (enc.getSex() != null && !enc.getSex().equals("unknown")) {
                sex = enc.getSex();
                setVersion();
                return getSex();
            }
        }
        return getSex();
    }

    public String setSexFromEncounters() {
        return setSexFromEncounters(false);
    }

    public double getLastEstimatedSize() {
        double lastSize = 0;

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getSizeAsDouble() != null) && (temp.getSize() > lastSize)) {
                lastSize = temp.getSize();
            }
        }
        return lastSize;
    }

    public String getLastLifeStage() {
        Encounter[] encs = this.getDateSortedEncounters();

        if ((encs == null) || (encs.length < 1)) return null;
        for (int i = 0; i < encs.length; i++) {
            if (encs[i].getLifeStage() != null) return encs[i].getLifeStage();
        }
        return null;
    }

    public boolean wasSightedInLocationCode(String locationCode) {
        for (int c = 0; c < encounters.size(); c++) {
            try {
                Encounter temp = (Encounter)encounters.get(c);
                if ((temp.getLocationID() != null) && (!temp.getLocationID().trim().equals("")) &&
                    (temp.getLocationID().trim().equals(locationCode))) {
                    return true;
                }
            } catch (NullPointerException npe) { return false; }
        }
        return false;
    }

    public ArrayList<String> participatesInTheseVerbatimEventDates() {
        ArrayList<String> vbed = new ArrayList<String>();

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getVerbatimEventDate() != null) &&
                (!vbed.contains(temp.getVerbatimEventDate()))) {
                vbed.add(temp.getVerbatimEventDate());
            }
        }
        return vbed;
    }

    public ArrayList<String> participatesInTheseLocationIDs() {
        ArrayList<String> vbed = new ArrayList<String>();

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getLocationID() != null) && (!vbed.contains(temp.getLocationID()))) {
                vbed.add(temp.getLocationID());
            }
        }
        return vbed;
    }

    public int getNumberLocations() {
        return this.numberLocations;
    }

    public int refreshNumberLocations() {
        this.numberLocations = this.participatesInTheseLocationIDs().size();
        return this.numberLocations;
    }

    public boolean wasSightedInVerbatimEventDate(String ved) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getVerbatimEventDate() != null) &&
                (temp.getVerbatimEventDate().equals(ved))) {
                return true;
            }
        }
        return false;
    }

    public boolean wasSightedByUser(String user) {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getSubmitterID() != null) && (temp.getSubmitterID().equals(user))) {
                return true;
            }
        }
        return false;
    }

    public int getMaxNumYearsBetweenSightings() {
        return maxYearsBetweenResightings;
    }

    public int getEarliestSightingYear() {
        int lowestYear = 5000;

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() < lowestYear) && (temp.getYear() > 0)) {
                lowestYear = temp.getYear();
            }
        }
        return lowestYear;
    }

    public long getEarliestSightingTime() {
        long lowestTime = GregorianCalendar.getInstance().getTimeInMillis();

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getDateInMilliseconds() != null) &&
                (temp.getDateInMilliseconds() < lowestTime) && (temp.getYear() > 0))
                lowestTime = temp.getDateInMilliseconds();
        }
        return lowestTime;
    }

    public String getSeriesCode() {
        return seriesCode;
    }

    public Vector getInterestedResearchers() {
        return interestedResearchers;
    }

    public void addInterestedResearcher(String email) {
        if (interestedResearchers == null) { interestedResearchers = new Vector(); }
        interestedResearchers.add(email);
        setVersion();
    }

    public void removeInterestedResearcher(String email) {
        if (interestedResearchers != null) {
            for (int i = 0; i < interestedResearchers.size(); i++) {
                String rName = (String)interestedResearchers.get(i);
                if (rName.equals(email)) {
                    interestedResearchers.remove(i);
                }
            }
        }
        setVersion();
    }

    public void setSeriesCode(String newCode) {
        seriesCode = newCode;
        setVersion();
    }

    // Adds a satellite tag data file for this MarkedIndividual.
    public void addDataFile(String dataFile) {
        if (dataFiles == null) { dataFiles = new Vector(); }
        dataFiles.add(dataFile);
        setVersion();
    }

    // Removes a satellite tag data file for this MarkedIndividual.
    public void removeDataFile(String dataFile) {
        if (dataFiles != null) {
            dataFiles.remove(dataFile);
        }
        setVersion();
    }

    public int getNumberTrainableEncounters() {
        int count = 0;

        for (int iter = 0; iter < encounters.size(); iter++) {
            Encounter enc = (Encounter)encounters.get(iter);
            if ((enc.getSpots() != null) && (enc.getSpots().size() > 0)) {
                count++;
            }
        }
        return count;
    }

    public int getNumberRightTrainableEncounters() {
        int count = 0;

        for (int iter = 0; iter < encounters.size(); iter++) {
            Encounter enc = (Encounter)encounters.get(iter);
            if (enc.getRightSpots().size() > 0) {
                count++;
            }
        }
        return count;
    }

    public Vector getTrainableEncounters() {
        int count = 0;
        Vector results = new Vector();

        for (int iter = 0; iter < encounters.size(); iter++) {
            Encounter enc = (Encounter)encounters.get(iter);
            if (enc.getSpots().size() > 0) {
                results.add(enc);
            }
        }
        return results;
    }

    public Vector getRightTrainableEncounters() {
        int count = 0;
        Vector results = new Vector();

        for (int iter = 0; iter < encounters.size(); iter++) {
            Encounter enc = (Encounter)encounters.get(iter);
            if (enc.getRightSpots().size() > 0) {
                results.add(enc);
            }
        }
        return results;
    }

    // months 1-12, days, 1-31
    // TODO: evaluate and remove if deprecated
    public double avgLengthInPeriod(int m_startYear, int m_startMonth, int m_endYear,
        int m_endMonth) {
        double avgLength = 0;
        int numMeasurements = 0;
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int startYear = m_startYear;
        int startMonth = m_startMonth;

        // test that start and end dates are not reversed
        if (endYear < startYear) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        } else if ((endYear == startYear) && (endMonth < startMonth)) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        }
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getYear() > startYear) && (temp.getYear() < endYear)) {
                if ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0)) {
                    avgLength += temp.getSize();
                    numMeasurements++;
                }
            } else if ((temp.getYear() == startYear) && (temp.getYear() < endYear) &&
                (temp.getMonth() >= startMonth)) {
                if ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0)) {
                    avgLength += temp.getSize();
                    numMeasurements++;
                }
            } else if ((temp.getYear() > startYear) && (temp.getYear() == endYear) &&
                (temp.getMonth() <= endMonth)) {
                if ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0)) {
                    avgLength += temp.getSize();
                    numMeasurements++;
                }
            } else if ((temp.getYear() >= startYear) && (temp.getYear() <= endYear) &&
                (temp.getMonth() >= startMonth) && (temp.getMonth() <= endMonth)) {
                if ((temp.getSizeAsDouble() != null) && (temp.getSize() > 0)) {
                    avgLength += temp.getSize();
                    numMeasurements++;
                }
            }
        }
        if (numMeasurements > 0) {
            return (avgLength / numMeasurements);
        } else {
            return 0.0;
        }
    }

    public Double getAverageMeasurementInPeriod(int m_startYear, int m_startMonth, int m_endYear,
        int m_endMonth, String measurementType) {
        double avgMeasurement = 0;
        int numMeasurements = 0;
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int startYear = m_startYear;
        int startMonth = m_startMonth;

        // test that start and end dates are not reversed
        if (endYear < startYear) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        } else if ((endYear == startYear) && (endMonth < startMonth)) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        }
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.hasMeasurement(measurementType)) {
                List<Measurement> measures = temp.getMeasurements();
                if ((temp.getYear() > startYear) && (temp.getYear() < endYear)) {
                    if (temp.getMeasurement(measurementType) != null) {
                        avgMeasurement += temp.getMeasurement(measurementType).getValue();
                        numMeasurements++;
                    }
                } else if ((temp.getYear() == startYear) && (temp.getYear() < endYear) &&
                    (temp.getMonth() >= startMonth)) {
                    if (temp.getMeasurement(measurementType) != null) {
                        avgMeasurement += temp.getMeasurement(measurementType).getValue();
                        numMeasurements++;
                    }
                } else if ((temp.getYear() > startYear) && (temp.getYear() == endYear) &&
                    (temp.getMonth() <= endMonth)) {
                    if (temp.getMeasurement(measurementType) != null) {
                        avgMeasurement += temp.getMeasurement(measurementType).getValue();
                        numMeasurements++;
                    }
                } else if ((temp.getYear() >= startYear) && (temp.getYear() <= endYear) &&
                    (temp.getMonth() >= startMonth) && (temp.getMonth() <= endMonth)) {
                    if (temp.getMeasurement(measurementType) != null) {
                        avgMeasurement += temp.getMeasurement(measurementType).getValue();
                        numMeasurements++;
                    }
                }
            }
        }
        if (numMeasurements > 0) {
            return (new Double(avgMeasurement / numMeasurements));
        } else {
            return null;
        }
    }

    public Double getAverageBiologicalMeasurementInPeriod(int m_startYear, int m_startMonth,
        int m_endYear, int m_endMonth, String measurementType) {
        double avgMeasurement = 0;
        int numMeasurements = 0;
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int startYear = m_startYear;
        int startMonth = m_startMonth;

        // test that start and end dates are not reversed
        if (endYear < startYear) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        } else if ((endYear == startYear) && (endMonth < startMonth)) {
            endYear = m_startYear;
            endMonth = m_startMonth;
            startYear = m_endYear;
            startMonth = m_endMonth;
        }
        for (int c = 0; c < encounters.size(); c++) {
            Encounter enc = (Encounter)encounters.get(c);
            if ((enc.getTissueSamples() != null) && (enc.getTissueSamples().size() > 0)) {
                List<TissueSample> samples = enc.getTissueSamples();
                int numTissueSamples = samples.size();
                for (int h = 0; h < numTissueSamples; h++) {
                    TissueSample temp = samples.get(h);
                    if (temp.hasMeasurement(measurementType)) {
                        List<BiologicalMeasurement> measures = temp.getBiologicalMeasurements();
                        if ((enc.getYear() > startYear) && (enc.getYear() < endYear)) {
                            if (temp.getBiologicalMeasurement(measurementType) != null) {
                                avgMeasurement += temp.getBiologicalMeasurement(
                                    measurementType).getValue();
                                numMeasurements++;
                            }
                        } else if ((enc.getYear() == startYear) && (enc.getYear() < endYear) &&
                            (enc.getMonth() >= startMonth)) {
                            if (temp.getBiologicalMeasurement(measurementType) != null) {
                                avgMeasurement += temp.getBiologicalMeasurement(
                                    measurementType).getValue();
                                numMeasurements++;
                            }
                        } else if ((enc.getYear() > startYear) && (enc.getYear() == endYear) &&
                            (enc.getMonth() <= endMonth)) {
                            if (temp.getBiologicalMeasurement(measurementType) != null) {
                                avgMeasurement += temp.getBiologicalMeasurement(
                                    measurementType).getValue();
                                numMeasurements++;
                            }
                        } else if ((enc.getYear() >= startYear) && (enc.getYear() <= endYear) &&
                            (enc.getMonth() >= startMonth) && (enc.getMonth() <= endMonth)) {
                            if (temp.getBiologicalMeasurement(measurementType) != null) {
                                avgMeasurement += temp.getBiologicalMeasurement(
                                    measurementType).getValue();
                                numMeasurements++;
                            }
                        }
                    }
                }
            }
        }
        if (numMeasurements > 0) {
            return (new Double(avgMeasurement / numMeasurements));
        } else {
            return null;
        }
    }

    public String getDateTimeCreated() {
        if (dateTimeCreated != null) {
            return dateTimeCreated;
        }
        return "";
    }

    public String getDateLatestSighting() {
        if (dateTimeLatestSighting != null) {
            return dateTimeLatestSighting;
        }
        return "";
    }

    public void setDateTimeCreated(String time) {
        dateTimeCreated = time;
        setVersion();
    }

    public void setDateTimeLatestSighting(String time) {
        dateTimeLatestSighting = time;
        setVersion();
    }

    public String getDynamicProperties() {
        return dynamicProperties;
    }

    public void setDynamicProperties(String dprop) {
        this.dynamicProperties = dprop;
        setVersion();
    }

    public void setDynamicProperty(String name, String value) {
        name = name.replaceAll(";", "_").trim().replaceAll("%20", " ");
        value = value.replaceAll(";", "_").trim();
        if (dynamicProperties == null) {
            dynamicProperties = name + "=" + value + ";";
        } else {
            // let's create a TreeMap of the properties
            TreeMap<String, String> tm = new TreeMap<String, String>();
            StringTokenizer st = new StringTokenizer(dynamicProperties, ";");
            while (st.hasMoreTokens()) {
                String token = st.nextToken();
                int equalPlace = token.indexOf("=");
                tm.put(token.substring(0, equalPlace), token.substring(equalPlace + 1));
            }
            if (tm.containsKey(name)) {
                tm.remove(name);
                tm.put(name, value);

                // now let's recreate the dynamicProperties String
                String newProps = tm.toString();
                int stringSize = newProps.length();
                dynamicProperties = newProps.substring(1, (stringSize - 1)).replaceAll(", ",
                    ";") + ";";
            } else {
                dynamicProperties = dynamicProperties + name + "=" + value + ";";
            }
        }
        setVersion();
    }

    public String getDynamicPropertyValue(String name) {
        if (dynamicProperties != null) {
            name = name.replaceAll("%20", " ");
            // let's create a TreeMap of the properties
            TreeMap<String, String> tm = new TreeMap<String, String>();
            StringTokenizer st = new StringTokenizer(dynamicProperties, ";");
            while (st.hasMoreTokens()) {
                String token = st.nextToken();
                int equalPlace = token.indexOf("=");
                try {
                    tm.put(token.substring(0, equalPlace), token.substring(equalPlace + 1));
                } catch (IndexOutOfBoundsException ioob) {}
            }
            if (tm.containsKey(name)) { return tm.get(name); }
        }
        return null;
    }

    public void removeDynamicProperty(String name) {
        name = name.replaceAll(";", "_").trim().replaceAll("%20", " ");
        if (dynamicProperties != null) {
            // let's create a TreeMap of the properties
            TreeMap<String, String> tm = new TreeMap<String, String>();
            StringTokenizer st = new StringTokenizer(dynamicProperties, ";");
            while (st.hasMoreTokens()) {
                String token = st.nextToken();
                int equalPlace = token.indexOf("=");
                tm.put(token.substring(0, (equalPlace)), token.substring(equalPlace + 1));
            }
            if (tm.containsKey(name)) {
                tm.remove(name);

                // now let's recreate the dynamicProperties String
                String newProps = tm.toString();
                int stringSize = newProps.length();
                dynamicProperties = newProps.substring(1, (stringSize - 1)).replaceAll(", ",
                    ";") + ";";
            }
        }
        setVersion();
    }

    public ArrayList<Keyword> getAllAppliedKeywordNames(Shepherd myShepherd) {
        ArrayList<Keyword> al = new ArrayList<Keyword>();
        int numEncounters = encounters.size();

        for (int i = 0; i < numEncounters; i++) {
            Encounter enc = (Encounter)encounters.get(i);
            Iterator<Keyword> it = myShepherd.getAllKeywords();
            while (it.hasNext()) {
                Keyword word = it.next();
                if (enc.hasKeyword(word) && (!al.contains(word))) {
                    al.add(word);
                }
            }
        }
        return al;
    }

    public ArrayList<TissueSample> getAllTissueSamples() {
        ArrayList<TissueSample> al = new ArrayList<TissueSample>();

        if (encounters != null) {
            int numEncounters = encounters.size();
            for (int i = 0; i < numEncounters; i++) {
                Encounter enc = (Encounter)encounters.get(i);
                if (enc.getTissueSamples() != null) {
                    List<TissueSample> list = enc.getTissueSamples();
                    if (list.size() > 0) {
                        al.addAll(list);
                    }
                }
            }
            return al;
        }
        return null;
    }

    public ArrayList<SinglePhotoVideo> getAllSinglePhotoVideo() {
        ArrayList<SinglePhotoVideo> al = new ArrayList<SinglePhotoVideo>();
        int numEncounters = encounters.size();

        for (int i = 0; i < numEncounters; i++) {
            Encounter enc = (Encounter)encounters.get(i);
            if (enc.getSinglePhotoVideo() != null) {
                List<SinglePhotoVideo> list = enc.getSinglePhotoVideo();
                if (list.size() > 0) {
                    al.addAll(list);
                }
            }
        }
        return al;
    }

    public ArrayList<String> getAllValuesForDynamicProperty(String propertyName) {
        ArrayList<String> listPropertyValues = new ArrayList<String>();

        // first, check if the individual has the property applied
        if (getDynamicPropertyValue(propertyName) != null) {
            listPropertyValues.add(getDynamicPropertyValue(propertyName));
        }
        // next check the encounters
        int numEncounters = encounters.size();
        for (int i = 0; i < numEncounters; i++) {
            Encounter enc = (Encounter)encounters.get(i);
            if (enc.getDynamicPropertyValue(propertyName) != null) {
                listPropertyValues.add(enc.getDynamicPropertyValue(propertyName));
            }
        }
        return listPropertyValues;
    }

    // Returns the patterning type evident on this MarkedIndividual instance.
    public String getPatterningCode() {
        int numEncs = encounters.size();

        for (int i = 0; i < numEncs; i++) {
            Encounter enc = (Encounter)encounters.get(i);
            if (enc.getPatterningCode() != null) { return enc.getPatterningCode(); }
        }
        return null;
    }

    // Sets the patterning type evident on this MarkedIndividual instance.
    public void setPatterningCode(String newCode) {
        this.patterningCode = newCode;
        setVersion();
    }

    public void resetMaxNumYearsBetweenSightings() {
        int maxYears = 0;
        int lowestYear = 3000;
        int highestYear = 0;

        if (encounters != null) {
            for (int c = 0; c < encounters.size(); c++) {
                Encounter temp = (Encounter)encounters.get(c);
                if ((temp.getYear() < lowestYear) && (temp.getYear() > 0))
                    lowestYear = temp.getYear();
                if (temp.getYear() > highestYear) highestYear = temp.getYear();
                maxYears = highestYear - lowestYear;
                if (maxYears < 0) { maxYears = 0; }
            }
        }
        maxYearsBetweenResightings = maxYears;
        setVersion();
    }

    public String sidesSightedInPeriod(int m_startYear, int m_startMonth, int m_startDay,
        int m_endYear, int m_endMonth, int m_endDay, String locCode) {
        int endYear = m_endYear;
        int endMonth = m_endMonth;
        int endDay = m_endDay;
        int startYear = m_startYear;
        int startMonth = m_startMonth;
        int startDay = m_startDay;
        GregorianCalendar gcMin = new GregorianCalendar(startYear, startMonth - 1, startDay);
        GregorianCalendar gcMax = new GregorianCalendar(endYear, endMonth - 1, endDay);
        boolean left = false;
        boolean right = false;
        boolean leftRightTogether = false;

        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.getLocationCode().startsWith(locCode)) {
                if ((temp.getDateInMilliseconds() != null) &&
                    (temp.getDateInMilliseconds() >= gcMin.getTimeInMillis()) &&
                    (temp.getDateInMilliseconds() <= gcMax.getTimeInMillis())) {
                    if (temp.getNumRightSpots() > 0) { right = true; }
                    if (temp.getNumSpots() > 0) { left = true; }
                    if ((temp.getNumRightSpots() > 0) && (temp.getNumSpots() > 0)) {
                        leftRightTogether = true;
                    }
                }
            }
        }
        if (leftRightTogether) { return "3"; } else if (left && right) {
            return "4";
        } else if (left) { return "1"; } else if (right) { return "2"; } else {
            return "0";
        }
    }

    public String getGenusSpecies() {
        return getTaxonomyString();
    }

    // if not set on this, then drill down into encounters until we find one
    public String getGenusSpeciesDeep() {
        if (getTaxonomyString() != null) return getTaxonomyString();
        if (Util.collectionIsEmptyOrNull(encounters)) return null;
        for (Encounter enc : encounters) {
            String s = Util.taxonomyString(enc.getGenus(), enc.getSpecificEpithet());
            if (s != null) return s; // return first one we hit
        }
        return null;
    }

// Returns the first haplotype found in the Encounter objects for this MarkedIndividual.
    public String getHaplotype() {
        return localHaplotypeReflection;
    }

    public String getGeneticSex() {
        for (int c = 0; c < encounters.size(); c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if (temp.getGeneticSex() != null) { return temp.getGeneticSex(); }
        }
        return null;
    }

    public boolean hasLocusAndAllele(String locus, Integer alleleValue) {
        ArrayList<TissueSample> samples = getAllTissueSamples();
        int numSamples = samples.size();

        for (int i = 0; i < numSamples; i++) {
            TissueSample sample = samples.get(i);
            if (sample.getGeneticAnalyses() != null) {
                List<GeneticAnalysis> analyses = sample.getGeneticAnalyses();
                int numAnalyses = analyses.size();
                for (int e = 0; e < numAnalyses; e++) {
                    GeneticAnalysis ga = analyses.get(e);
                    if (ga.getAnalysisType().equals("MicrosatelliteMarkers")) {
                        MicrosatelliteMarkersAnalysis msa = (MicrosatelliteMarkersAnalysis)ga;
                        if (msa.getLocus(locus) != null) {
                            Locus l = msa.getLocus(locus);
                            if (l.hasAllele(alleleValue)) { return true; }
                        }
                    }
                }
            }
        }
        return false;
    }

    public ArrayList<Integer> getAlleleValuesForLocus(String locus) {
        ArrayList<Integer> matchingValues = new ArrayList<Integer>();
        ArrayList<TissueSample> samples = getAllTissueSamples();
        int numSamples = samples.size();

        for (int i = 0; i < numSamples; i++) {
            TissueSample sample = samples.get(i);
            if (sample.getGeneticAnalyses() != null) {
                List<GeneticAnalysis> analyses = sample.getGeneticAnalyses();
                int numAnalyses = analyses.size();
                for (int e = 0; e < numAnalyses; e++) {
                    GeneticAnalysis ga = analyses.get(e);
                    if (ga.getAnalysisType().equals("MicrosatelliteMarkers")) {
                        MicrosatelliteMarkersAnalysis msa = (MicrosatelliteMarkersAnalysis)ga;
                        if (msa.getLocus(locus) != null) {
                            Locus l = msa.getLocus(locus);
                            if ((l.getAllele0() != null)) { matchingValues.add(l.getAllele0()); }
                            if ((l.getAllele1() != null)) { matchingValues.add(l.getAllele1()); }
                            if ((l.getAllele2() != null)) { matchingValues.add(l.getAllele2()); }
                            if ((l.getAllele3() != null)) { matchingValues.add(l.getAllele3()); }
                        }
                    }
                }
            }
        }
        return matchingValues;
    }

    public boolean hasLocus(String locus) {
        ArrayList<TissueSample> samples = getAllTissueSamples();
        int numSamples = samples.size();

        for (int i = 0; i < numSamples; i++) {
            TissueSample sample = samples.get(i);
            if (sample.getGeneticAnalyses() != null) {
                List<GeneticAnalysis> analyses = sample.getGeneticAnalyses();
                int numAnalyses = analyses.size();
                for (int e = 0; e < numAnalyses; e++) {
                    GeneticAnalysis ga = analyses.get(e);
                    if (ga.getAnalysisType().equals("MicrosatelliteMarkers")) {
                        MicrosatelliteMarkersAnalysis msa = (MicrosatelliteMarkersAnalysis)ga;
                        if (msa.getLocus(locus) != null) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    public boolean hasMsMarkers() {
        ArrayList<TissueSample> samples = getAllTissueSamples();

        if (samples != null) {
            int numSamples = samples.size();
            for (int i = 0; i < numSamples; i++) {
                TissueSample sample = samples.get(i);
                if (sample.getGeneticAnalyses() != null) {
                    List<GeneticAnalysis> analyses = sample.getGeneticAnalyses();
                    int numAnalyses = analyses.size();
                    for (int e = 0; e < numAnalyses; e++) {
                        GeneticAnalysis ga = analyses.get(e);
                        if (ga.getAnalysisType().equals("MicrosatelliteMarkers")) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    public boolean hasGeneticSex() {
        ArrayList<TissueSample> samples = getAllTissueSamples();
        int numSamples = samples.size();

        for (int i = 0; i < numSamples; i++) {
            TissueSample sample = samples.get(i);
            if (sample.getGeneticAnalyses() != null) {
                List<GeneticAnalysis> analyses = sample.getGeneticAnalyses();
                int numAnalyses = analyses.size();
                for (int e = 0; e < numAnalyses; e++) {
                    GeneticAnalysis ga = analyses.get(e);
                    if (ga.getAnalysisType().equals("SexAnalysis")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

// Obtains the email addresses of all submitters, photographs, and others to notify.
    public List<String> getAllEmailsToUpdate() {
        ArrayList<String> notifyUs = new ArrayList<String>();
        int numEncounters = encounters.size();

        // int numUnidetifiableEncounters=unidentifiableEncounters.size();
        // process encounters
        for (int i = 0; i < numEncounters; i++) {
            Encounter enc = (Encounter)encounters.get(i);
            List<User> allUsers = new ArrayList<User>();
            if (enc.getSubmitters() != null) allUsers.addAll(enc.getSubmitters());
            if (enc.getPhotographers() != null) allUsers.addAll(enc.getPhotographers());
            if (enc.getInformOthers() != null) allUsers.addAll(enc.getInformOthers());
            int numUsers = allUsers.size();
            for (int k = 0; k < numUsers; k++) {
                User use = allUsers.get(k);
                if ((use.getEmailAddress() != null) && (!use.getEmailAddress().trim().equals(""))) {
                    notifyUs.add(use.getEmailAddress());
                }
            }
        }
        return notifyUs;
    }

    public float distFrom(float lat1, float lng1, float lat2, float lng2) {
        double earthRadius = 3958.75;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1)) *
            Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        double dist = earthRadius * c;
        int meterConversion = 1609;

        return new Float(dist * meterConversion).floatValue();
    }

    public Float getMaxDistanceBetweenTwoSightings() {
        int numEncs = encounters.size();
        Float maxDistance = new Float(0);

        if (numEncs > 1) {
            for (int y = 0; y < numEncs; y++) {
                Encounter thisEnc = (Encounter)encounters.get(y);
                if ((thisEnc.getLatitudeAsDouble() != null) &&
                    (thisEnc.getLongitudeAsDouble() != null)) {
                    for (int z = (y + 1); z < numEncs; z++) {
                        Encounter nextEnc = (Encounter)encounters.get(z);
                        if ((nextEnc.getLatitudeAsDouble() != null) &&
                            (nextEnc.getLongitudeAsDouble() != null)) {
                            try {
                                Float tempMaxDistance = distFrom(new Float(
                                    thisEnc.getLatitudeAsDouble()),
                                    new Float(thisEnc.getLongitudeAsDouble()),
                                    new Float(nextEnc.getLatitudeAsDouble()),
                                    new Float(nextEnc.getLongitudeAsDouble()));
                                if (tempMaxDistance > maxDistance) {
                                    maxDistance = tempMaxDistance;
                                }
                            } catch (Exception e) {
                                e.printStackTrace();
                                System.out.println(
                                    "Hit an NPE when calculating distance between: " +
                                    thisEnc.getCatalogNumber() + " and " +
                                    nextEnc.getCatalogNumber());
                            }
                        }
                    }
                }
            }
        }
        return maxDistance;
    }

    public long getMaxTimeBetweenTwoSightings() {
        int numEncs = encounters.size();
        long maxTime = 0;

        if (numEncs > 1) {
            for (int y = 0; y < numEncs; y++) {
                Encounter thisEnc = (Encounter)encounters.get(y);
                for (int z = (y + 1); z < numEncs; z++) {
                    Encounter nextEnc = (Encounter)encounters.get(z);
                    if ((thisEnc.getDateInMilliseconds() != null) &&
                        (nextEnc.getDateInMilliseconds() != null)) {
                        long tempMaxTime = Math.abs(thisEnc.getDateInMilliseconds().longValue() -
                            nextEnc.getDateInMilliseconds().longValue());
                        if (tempMaxTime > maxTime) { maxTime = tempMaxTime; }
                    }
                }
            }
        }
        return maxTime;
    }

    public ArrayList<String> getAllAssignedUsers() {
        ArrayList<String> allIDs = new ArrayList<String>();

        // add an alt IDs for the individual's encounters
        int numEncs = encounters.size();

        for (int c = 0; c < numEncs; c++) {
            Encounter temp = (Encounter)encounters.get(c);
            if ((temp.getAssignedUsername() != null) &&
                (!allIDs.contains(temp.getAssignedUsername()))) {
                allIDs.add(temp.getAssignedUsername());
            }
        }
        return allIDs;
    }

// DO NOT SET DIRECTLY!!
    public void doNotSetLocalHaplotypeReflection(String myHaplo) {
        if (myHaplo != null) { localHaplotypeReflection = myHaplo; } else {
            localHaplotypeReflection = null;
        }
    }

    public long getTimeOfBirth() { return timeOfBirth; }
    public long getTimeOfDeath() { return timeOfDeath; }
    public long getTimeofDeath() { return timeOfDeath; } // whats up with this of

    public void setTimeOfBirth(long newTime) {
        timeOfBirth = newTime;
        setVersion();
    }

    public void setTimeOfDeath(long newTime) {
        timeOfDeath = newTime;
        setVersion();
    }

    public List<Relationship> getAllRelationships(Shepherd myShepherd) {
        return myShepherd.getAllRelationshipsForMarkedIndividual(individualID);
    }

    public String getFomattedMSMarkersString(String[] loci) {
        StringBuffer sb = new StringBuffer();
        int numLoci = loci.length;

        for (int i = 0; i < numLoci; i++) {
            ArrayList<Integer> alleles = getAlleleValuesForLocus(loci[i]);
            if ((alleles.size() > 0) && (alleles.get(0) != null)) {
                sb.append(alleles.get(0) + " ");
            } else { sb.append("--- "); }
            if ((alleles.size() >= 2) && (alleles.get(1) != null)) {
                sb.append(alleles.get(1) + " ");
            } else { sb.append("--- "); }
        }
        return sb.toString();
    }

    public Float getMinDistanceBetweenTwoMarkedIndividuals(MarkedIndividual otherIndy) {
        DecimalFormat df = new DecimalFormat("#.#");
        Float minDistance = new Float(1000000);

        if ((encounters != null) && (encounters.size() > 0) &&
            (otherIndy.getEncounters() != null) && (otherIndy.getEncounters().size() > 0)) {
            int numEncs = encounters.size();
            int numOtherEncs = otherIndy.getEncounters().size();
            if (numEncs > 0) {
                for (int y = 0; y < numEncs; y++) {
                    Encounter thisEnc = (Encounter)encounters.get(y);
                    if ((thisEnc.getLatitudeAsDouble() != null) &&
                        (thisEnc.getLongitudeAsDouble() != null)) {
                        for (int z = 0; z < numOtherEncs; z++) {
                            Encounter nextEnc = otherIndy.getEncounter(z);
                            if ((nextEnc.getLatitudeAsDouble() != null) &&
                                (nextEnc.getLongitudeAsDouble() != null)) {
                                try {
                                    Float tempMinDistance = distFrom(new Float(
                                        thisEnc.getLatitudeAsDouble()),
                                        new Float(thisEnc.getLongitudeAsDouble()),
                                        new Float(nextEnc.getLatitudeAsDouble()),
                                        new Float(nextEnc.getLongitudeAsDouble()));
                                    if (tempMinDistance < minDistance) {
                                        minDistance = tempMinDistance;
                                    }
                                } catch (Exception e) {
                                    e.printStackTrace();
                                    System.out.println(
                                        "Hit an NPE when calculating distance between: " +
                                        thisEnc.getCatalogNumber() + " and " +
                                        nextEnc.getCatalogNumber());
                                }
                            }
                        }
                    }
                }
            }
        }
        if (minDistance > 999999) minDistance = new Float(-1);
        return minDistance;
    }

    // convenience function to Collaboration permissions
    public boolean canUserAccess(HttpServletRequest request) {
        return Collaboration.canUserAccessMarkedIndividual(this, request);
    }

    // view ACL for the generic /api/v3 GET path (see Base.jsonForApiGet). a user may view this
    // individual if they are an admin or can view at least one of its encounters. an individual
    // with no encounters grants no view access (rather than being visible to any logged-in user).
    @Override public boolean canUserView(User user, Shepherd myShepherd) {
        if (user == null) return false;
        if (user.isAdmin(myShepherd)) return true;
        return hasVisibleEncounter(enc -> enc.canUserView(user, myShepherd));
    }

    boolean hasVisibleEncounter(Predicate<Encounter> visible) {
        List<Encounter> all = getEncounters();
        return all != null && all.stream().filter(Objects::nonNull).anyMatch(visible);
    }

    @Override protected org.json.JSONObject documentForApiGet(Shepherd myShepherd, User user)
    throws IOException {
        if (user.isAdmin(myShepherd)) return super.documentForApiGet(myShepherd, user);
        IndividualApiView view = new IndividualApiView(this, user, myShepherd);
        if (view.visible.isEmpty()) return null;
        StringWriter out = new StringWriter();
        try (JsonGenerator jgen = new JsonFactory().createGenerator(out)) {
            jgen.writeStartObject();
            writeDocument(jgen, myShepherd, view);
            jgen.writeEndObject();
        }
        return new org.json.JSONObject(out.toString());
    }

    // see note on Base class
    public List<String> userIdsWithViewAccess(Shepherd myShepherd) {
        List<String> ids = new ArrayList<String>();

        for (User user : myShepherd.getAllUsers()) {
            if (user.getId() != null) ids.add(user.getId());
        }
        return ids;
    }

    // see note on Base class
    public List<String> userIdsWithEditAccess(Shepherd myShepherd) {
        List<String> ids = new ArrayList<String>();

        for (User user : myShepherd.getAllUsers()) {
            if (user.getId() != null) ids.add(user.getId());
        }
        return ids;
    }

    public JSONObject sanitizeJson(HttpServletRequest request, JSONObject jobj)
    throws JSONException {
        jobj.put("displayName", this.getDisplayName(request));
        if (this.canUserAccess(request)) return jobj;
        jobj.remove("numberLocations");
        jobj.remove("sex");
        jobj.remove("numberEncounters");
        jobj.remove("timeOfDeath");
        jobj.remove("timeOfBirth");
        jobj.remove("maxYearsBetweenResightings");
        jobj.remove("nickName");
        jobj.remove("nickNamer");
        jobj.put("_sanitized", true);
        return jobj;
    }

    public JSONObject decorateJson(HttpServletRequest request, JSONObject jobj)
    throws JSONException {
        jobj.remove("nickName");
        jobj.put("nickName", this.getNickName());
        // System.out.println("Put displayName in sanitizeJSON: "+jobj.get("displayName"));
        return jobj;
    }

// Returns a somewhat rest-like JSON object containing the metadata
    public JSONObject uiJson(HttpServletRequest request)
    throws JSONException {
        return uiJson(request, true);
    }

    // Returns a somewhat rest-like JSON object containing the metadata
    public JSONObject uiJson(HttpServletRequest request, boolean includeEncounters)
    throws JSONException {
        JSONObject jobj = new JSONObject();

        jobj.put("individualID", this.getIndividualID());
        jobj.put("displayName", this.getDisplayName(request));
        jobj.put("id", this.getId());
        jobj.put("url", this.getUrl(request));
        jobj.put("sex", this.getSex());
        jobj.put("nickname", this.getNickName());
        jobj.put("numberEncounters", this.getNumEncounters());
        jobj.put("numberLocations", this.getNumberLocations());
        jobj.put("maxYearsBetweenResightings", getMaxNumYearsBetweenSightings());
        // note this does not re-compute thumbnail url (so we can get thumbnails on searchResults in a reasonable time)
        jobj.put("thumbnailUrl", this.thumbnailUrl);
        jobj.put("livingStatus", this.isDeceased() ? "dead" : "alive");

        Vector<String> encIDs = new Vector<String>();
        Encounter firstEncounter = null;
        Encounter lastEncounter = null;
        for (Encounter enc : this.getDateSortedEncounters()) {
            encIDs.add(enc.getCatalogNumber());
            if (firstEncounter == null) firstEncounter = enc;
            lastEncounter = enc;
        }
        if (includeEncounters) jobj.put("encounterIDs", encIDs.toArray());
        if (firstEncounter != null) jobj.put("firstSightingDate", firstEncounter.getDate());
        if (lastEncounter != null) jobj.put("mostRecentSightingDate", lastEncounter.getDate());
        return sanitizeJson(request, decorateJson(request, jobj));
    }

    public String getUrl(HttpServletRequest request) {
        return request.getScheme() + "://" + CommonConfiguration.getURLLocation(request) +
                   "/individuals.jsp?number=" + this.getIndividualID();
    }

    /**
     * returns an array of the MediaAsset sanitized JSON, because whenever UI queries our DB (regardless of class query), all they want in return are
     * MediaAssets; does not include metadata
     **/
    public org.datanucleus.api.rest.orgjson.JSONArray sanitizeMedia(HttpServletRequest request)
    throws org.datanucleus.api.rest.orgjson.JSONException {
        org.datanucleus.api.rest.orgjson.JSONArray resultArray =
            new org.datanucleus.api.rest.orgjson.JSONArray();
        for (int i = 0; i < encounters.size(); i++) {
            Encounter tempEnc = (Encounter)encounters.get(i);
            Util.concatJsonArrayInPlace(resultArray, tempEnc.sanitizeMedia(request));
        }
        return resultArray;
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getExemplarImages(
        Shepherd myShepherd, HttpServletRequest req)
    throws JSONException {
        return getExemplarImages(myShepherd, req, 5);
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getExemplarImages(
        Shepherd myShepherd, HttpServletRequest req, int numResults)
    throws JSONException {
        return getExemplarImages(myShepherd, req, numResults, "_mid");
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getExemplarImages(
        Shepherd myShepherd, HttpServletRequest req, int numResults, String imageSize)
    throws JSONException {
        ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> al = new ArrayList<org.datanucleus.api.rest.orgjson.JSONObject>();
        List<MediaAsset> assets = new ArrayList<MediaAsset>();
        String[] kwReadableNames = { "ProfilePhoto" };
        List<MediaAsset> profilePhotos = myShepherd.getKeywordPhotosForIndividual(this,
            kwReadableNames, 5);

        if (profilePhotos == null || profilePhotos.size() < numResults) {
            // add what we have
            if (profilePhotos != null) assets.addAll(profilePhotos);
            // but we need a few more examples
            String[] noKeywordNames = new String[0];
            List<MediaAsset> otherPhotos = myShepherd.getKeywordPhotosForIndividual(this,
                noKeywordNames, (numResults - assets.size()));
            if (otherPhotos != null) assets.addAll(otherPhotos);
        } else { assets = profilePhotos; }
        for (MediaAsset ma : assets) {
            if (ma != null) {
                JSONObject j = ma.sanitizeJson(req, new JSONObject());

                // we get a url which is potentially more detailed than we might normally be allowed (e.g. anonymous user)
                // we have a throw-away shepherd here which is fine since we only care about the url ultimately
                URL midURL = null;
                ArrayList<MediaAsset> kids = ma.findChildrenByLabel(myShepherd, imageSize);
                if ((kids != null) && (kids.size() > 0)) midURL = kids.get(0).webURL();
                if (midURL != null) j.put("url", midURL.toString()); // this overwrites url that was set in ma.sanitizeJson()
                if ((j != null) && (ma.getMimeTypeMajor() != null) &&
                    (ma.getMimeTypeMajor().equals("image"))) {
                    // put ProfilePhotos at the beginning
                    if (ma.hasKeyword("ProfilePhoto")) { al.add(0, j); }
                    // do nothing and don't include it if it has NoProfilePhoto keyword
                    // due to this dropout, you may get less than request
                    // but there may be less than requested anyway for any individual
                    else if (ma.hasKeyword("NoProfilePhoto")) {}
                    // otherwise, just add it to the bottom of the stack
                    else {
                        al.add(j);
                    }
                }
            }
            if (al.size() >= numResults) { return al; }
        }
        return al;
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getExemplarImagesWithKeywords(
        HttpServletRequest req, List<String> kwNames)
    throws JSONException {
        ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> al = new ArrayList<org.datanucleus.api.rest.orgjson.JSONObject>();
        List<String> kwNamesLeft = new ArrayList<String>(kwNames); // a copy of kwNames

        for (Encounter enc : this.getDateSortedEncounters()) {
            ArrayList<Annotation> anns = enc.getAnnotations();
            if ((anns == null) || (anns.size() < 1)) {
                continue;
            }
            for (Annotation ann : anns) {
                MediaAsset ma = ann.getMediaAsset();
                if (ma != null) {
                    JSONObject j = ma.sanitizeJson(req, new JSONObject());

                    // we get a url which is potentially more detailed than we might normally be allowed (e.g. anonymous user)
                    // we have a throw-away shepherd here which is fine since we only care about the url ultimately
                    URL midURL = null;
                    String context = ServletUtilities.getContext(req);
                    Shepherd myShepherd = new Shepherd(context);
                    myShepherd.setAction("MarkedIndividual.getExemplarImages");
                    myShepherd.beginDBTransaction();
                    ArrayList<MediaAsset> kids = ma.findChildrenByLabel(myShepherd, "_mid");
                    if ((kids != null) && (kids.size() > 0)) midURL = kids.get(0).webURL();
                    if (midURL != null) j.put("url", midURL.toString()); // this overwrites url that was set in ma.sanitizeJson()
                    myShepherd.rollbackDBTransaction();
                    myShepherd.closeDBTransaction();
                    if ((j != null) && (ma.getMimeTypeMajor() != null) &&
                        (ma.getMimeTypeMajor().equals("image"))) {
                        // here is the keyword filtering logic
                        String removeThisName = null; // awkward to avoid concurrent modification by removing kwName in the loop
                        for (String kwName : kwNamesLeft) {
                            if (ma.hasKeyword(kwName)) {
                                // position variable & logic ensures the keywords are returned in the same order
                                int position = kwNames.indexOf(kwName);
                                if (position > al.size()) position = al.size();
                                al.add(position, j); // we can ensure the first listed keyword is returned first
                                removeThisName = kwName;
                                break; // breaks the loop on this ma only
                            }
                        }
                        if (removeThisName != null) kwNamesLeft.remove(removeThisName);
                    }
                }
            }
            // }
        }
        return al;
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getBestKeywordPhotos(
        HttpServletRequest req, List<String> kwNames, Shepherd myShepherd)
    throws JSONException {
        return getBestKeywordPhotos(req, kwNames, false, myShepherd);
    }

    public ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> getBestKeywordPhotos(
        HttpServletRequest req, List<String> kwNames, boolean tryNoKeywords, Shepherd myShepherd)
    throws JSONException {
        ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> al = new ArrayList<org.datanucleus.api.rest.orgjson.JSONObject>();
        List<MediaAsset> assets = new ArrayList<MediaAsset>();

        for (String kwName : kwNames) {
            MediaAsset ma = myShepherd.getBestKeywordPhoto(this, kwName);
            if (ma != null) assets.add(ma);
        }
        if (tryNoKeywords) {
            int numMissingPhotos = 3 - assets.size();
            List<MediaAsset> leftovers = myShepherd.getPhotosForIndividual(this, numMissingPhotos);
            for (MediaAsset assy : leftovers) {
                if (!assets.contains(assy)) assets.add(assy);
            }
        }
        for (MediaAsset ma : assets) {
            JSONObject j = ma.sanitizeJson(req, new JSONObject());
            ArrayList<MediaAsset> kids = ma.findChildrenByLabel(myShepherd, "_mid");
            URL midURL = null;
            if ((kids != null) && (kids.size() > 0)) midURL = kids.get(0).webURL();
            if (midURL != null) j.put("url", midURL.toString()); // this overwrites url that was set in ma.sanitizeJson()
            if ((j != null) && (ma.getMimeTypeMajor() != null) &&
                (ma.getMimeTypeMajor().equals("image"))) {
                al.add(j);
            }
        }
        return al;
    }

    public org.datanucleus.api.rest.orgjson.JSONObject getExemplarImage(Shepherd myShepherd,
        HttpServletRequest req)
    throws JSONException {
        ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> al = getExemplarImages(myShepherd,
            req, 0);

        if (al != null && al.size() > 0) { return al.get(0); }
        return new JSONObject();
    }

    public org.datanucleus.api.rest.orgjson.JSONObject getExemplarThumbnail(Shepherd myShepherd,
        HttpServletRequest req)
    throws org.datanucleus.api.rest.orgjson.JSONException {
        ArrayList<org.datanucleus.api.rest.orgjson.JSONObject> al = getExemplarImages(myShepherd,
            req, 0, "_thumb");

        if (al != null && al.size() > 0) { return al.get(0); }
        return new JSONObject();
    }

    // WARNING! THIS IS ONLY CORRECT IF ITS LOGIC CORRESPONDS TO getExemplarImage
    public String getExemplarPhotographer() {
        for (Encounter enc : this.getDateSortedEncounters()) {
            if ((enc.getDynamicPropertyValue("PublicView") == null) ||
                (enc.getDynamicPropertyValue("PublicView").equals("Yes"))) {
                if ((enc.getDynamicPropertyValue("ShowPhotographer") == null) ||
                    (enc.getDynamicPropertyValue("ShowPhotographer").equals("Yes"))) {
                    return enc.getPhotographerName();
                } else { return ""; }
            }
        }
        return "";
    }

    // this simple version makes some assumptions: you already have list of collabs, and it is not visible
    public String collaborationLockHtml(HttpServletRequest request) {
        String context = "context0";

        context = ServletUtilities.getContext(request);
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("MarkedIndividual.class");
        myShepherd.beginDBTransaction();

        List<Collaboration> collabs = Collaboration.collaborationsForCurrentUser(request);
        ArrayList<String> uids = this.getAllAssignedUsers();
        ArrayList<String> open = new ArrayList<String>();
        String collabClass = "pending";
        String data = "";
        for (String u : uids) {
            Collaboration c = Collaboration.findCollaborationWithUser(u, collabs);
            if ((c == null) || (c.getState() == null)) {
                User user = myShepherd.getUser(u);
                String fullName = u;
                if (user.getFullName() != null) fullName = user.getFullName();
                open.add(u);
                data += "," + u + ":" + fullName.replace(",", " ").replace(":", " ").replace("\"",
                    " ");
            }
        }
        if (open.size() > 0) {
            collabClass = "new";
            data = data.substring(1);
        }
        myShepherd.rollbackDBTransaction();
        myShepherd.closeDBTransaction();
        return "<div class=\"row-lock " + collabClass +
                   " collaboration-button\" data-multiuser=\"" + data + "\">&nbsp;</div>";
    }

    public void refreshDependentProperties() {
        this.refreshNumberEncounters();
        this.refreshNumberLocations();
        this.resetMaxNumYearsBetweenSightings();
        this.refreshDateFirstIdentified();
        this.refreshDateLastestSighting();
        this.setVersion();
    }

    // to find an *exact match* on a name, you can use:   regex = "(^|.*;)NAME(;.*|$)";
    // NOTE: this is case-insentitive, and as such it squashes the regex as well, sorry!
    public static List<MarkedIndividual> findByNames(Shepherd myShepherd, String regex,
        String genus, String specificEpithet) {
        int idLimit = 2000; // this is cuz we get a stack overflow if we have too many.  :(  so kinda have to fail when we have too many

        System.out.println("findByNames regex: " + regex);
        List<MarkedIndividual> rtn = new ArrayList<MarkedIndividual>();
        if (NAMES_CACHE == null) return rtn; // snh
        if (regex == null) return rtn;
        List<String> nameIds = findNameIds(regex);
        if (nameIds.size() > idLimit) {
            System.out.println(
                "WARNING: MarkedIndividual.findByNames() found too many names; failing (" +
                nameIds.size() + " > " + idLimit + ")");
            return rtn;
        }
        // System.out.println("findByNames nameIds: "+nameIds.toString());
        return findByNameIds(myShepherd, nameIds, genus, specificEpithet);
    }

    public static List<MarkedIndividual> findByNames(Shepherd myShepherd, String regex) {
        return findByNames(myShepherd, regex, null, null);
    }

    private static List<MarkedIndividual> findByNameIds(Shepherd myShepherd, List<String> nameIds,
        String genus, String specificEpithet) {
        List<MarkedIndividual> rtn = new ArrayList<MarkedIndividual>();

        if (nameIds.size() < 1) return rtn;
        String taxonomyStringFilter = "";
        // blank ("") genus/specificEpithet must mean *no* taxonomy scope, not a
        // filter for empty-string taxonomy fields
        if (Util.stringExists(genus) && Util.stringExists(specificEpithet)) {
            genus = genus.trim();
            specificEpithet = specificEpithet.trim();
            taxonomyStringFilter = " && enc.genus == '" + genus + "' && enc.specificEpithet == '" +
                specificEpithet + "' VARIABLES org.ecocean.Encounter enc";
        }
        String jdoql =
            "SELECT FROM org.ecocean.MarkedIndividual WHERE encounters.contains(enc) && (names.id == "
            + String.join(" || names.id == ", nameIds) + ")" + taxonomyStringFilter;
        System.out.println("findByNameIds jdoql: " + jdoql);
        Query query = myShepherd.getPM().newQuery(jdoql);
        if (query == null) return rtn; // this is really only to save us while testing snh irl
        Collection c = (Collection)(query.execute());
        for (Object m : c) {
            MarkedIndividual ind = (MarkedIndividual)m;
            rtn.add(ind);
        }
        query.closeAll();
        return rtn;
    }

    // exact (whole-name), case-insensitive lookup backed by NAMES_CACHE. unlike
    // findByNames() the name is never treated as a regex, so names containing
    // regex metacharacters are safe. genus+specificEpithet (both required to
    // apply) scope matches to individuals with at least one encounter of that
    // taxonomy, same as findByNames().
    public static List<MarkedIndividual> findByExactName(Shepherd myShepherd, String name,
        String genus, String specificEpithet) {
        List<MarkedIndividual> rtn = new ArrayList<MarkedIndividual>();

        if ((name == null) || (NAMES_CACHE == null)) return rtn;
        String trimmed = name.trim();
        List<String> nameIds = new ArrayList<String>();
        for (Integer nid : NAMES_CACHE.keySet()) {
            String cached = NAMES_CACHE.get(nid);
            if (cached == null) continue;
            // cache value format: "<individualId>;<name1>;<name2>..."
            String[] parts = cached.split(";");
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].equalsIgnoreCase(trimmed)) {
                    nameIds.add(Integer.toString(nid));
                    break;
                }
            }
        }
        return findByNameIds(myShepherd, nameIds, genus, specificEpithet);
    }

    public static MarkedIndividual withName(Shepherd myShepherd, String name) {
        return withName(myShepherd, name, null, null);
    }

    // exact case-insensitive version of above func that returns 1 or 0 individuals
    public static MarkedIndividual withName(Shepherd myShepherd, String name, String genus,
        String specificEpithet) {
        String regex = "(^|.*;)" + name + "(;.*|$)";

        System.out.println("withName: " + genus + " " + specificEpithet);
        List<MarkedIndividual> inds = findByNames(myShepherd, regex, genus, specificEpithet);
        if (inds == null || inds.size() == 0) return null;
        if (inds.size() > 1)
            System.out.println("WARNING! MarkedIndividual.withName called for name " + name +
                ". THERE ARE " + inds.size() +
                " INDIVIDUALS WITH THIS NAME AND WE'RE RETURNING ONLY ONE.");
        return inds.get(0);
    }

    // used above, but also used in IndividualQueryProcessor, for example
    public static List<String> findNameIds(String regex) {
        List<String> nameIds = new ArrayList<String>();

        if (NAMES_CACHE == null) return nameIds;
        if (regex == null) return nameIds;
        for (Integer nid : NAMES_CACHE.keySet()) {
            if (NAMES_CACHE.get(nid).matches(regex.toLowerCase()))
                nameIds.add(Integer.toString(nid));
        }
        return nameIds;
    }

    // returns next integer-based value that follows pattern PREnnn (where 'nnn' is one-or-more digits!)
    // cache-key is lowercase, but we return respecting case of original prefix
    // in a perfect world, this would use a sequence in db to prevent race-conditions.   :/
    public static String nextNameByPrefix(String prefix) {
        return nextNameByPrefix(prefix, 0); // 0 means guess at length of zeroes
    }

    public static String nextNameByPrefix(String prefix, int zeroPadding) {
        if (NAMES_CACHE == null) return null; // snh
        if (NAMES_CACHE.size() < 1) return null; // on the off chance has not been init'ed  (snh?)
        if (prefix == null) return null;
        Pattern pat = Pattern.compile("(^|.*;)" + prefix.toLowerCase() + "(\\d+)(;.*|$)");
        BigInteger val = new BigInteger("0"); // will have +1 at end; see comment elsewhere about 0 vs 1 and heathens
        for (String c : NAMES_CACHE.values()) {
            Matcher mat = pat.matcher(c);
            if (!mat.find()) continue;
            if (zeroPadding < 1) zeroPadding = mat.group(2).length();
            BigInteger num = new BigInteger(mat.group(2));
            if (num.compareTo(val) > 0) val = num;
        }
        if (zeroPadding < 1) zeroPadding = 4; // if we had no guess (e.g. new?) lets be optimistic!
        return String.format("%s%0" + zeroPadding + "d", prefix, val.add(new BigInteger("1")));
    }

    // convenience method which uses the above prefix stuff
    public static String nextNameByLocationId(String locationId)
    throws IllegalArgumentException {
        if (!LocationID.isValidLocationID(locationId)) throw new IllegalArgumentException("invalid location id: " + locationId);
        String locPrefix = LocationID.getPrefixForLocationID(locationId, null);
        if (Util.stringIsEmptyOrNull(locPrefix)) throw new IllegalArgumentException("no prefix value for locationId: " + locationId);
        int locPad = LocationID.getPrefixDigitPaddingForLocationID(locationId, null);
        return nextNameByPrefix(locPrefix, locPad);
    }

    public static List<String> findNames(String regex) {
        List<String> names = new ArrayList<String>();

        if (NAMES_CACHE == null) return names; // snh
        if (regex == null) return names;
        for (Integer nid : NAMES_CACHE.keySet()) {
            if (NAMES_CACHE.get(nid).matches(regex.toLowerCase())) names.add(NAMES_CACHE.get(nid));
        }
        return names;
    }

    // only does once (when needed)
    public static boolean initNamesCache(final Shepherd myShepherd) {
        if ((NAMES_CACHE != null) && (NAMES_CACHE.size() > 0) && (NAMES_KEY_CACHE != null) &&
            (NAMES_KEY_CACHE.size() > 0)) return false;
        updateNamesCache(myShepherd);
        return true;
    }

    public static Map<Integer, String> updateNamesCache(final Shepherd myShepherd) {
        NAMES_CACHE = new HashMap<Integer, String>();
        NAMES_KEY_CACHE = new HashMap<Integer, String>();
        Query query = myShepherd.getPM().newQuery("SELECT FROM org.ecocean.MarkedIndividual");
        Collection c = (Collection)(query.execute());
        int numIndividuals = c.size();
        int currentIndy = 0;
        for (Object m : c) {
            currentIndy++;
            myShepherd.setAction("MarkedIndividual.initNamesCache_" + currentIndy + "_" +
                numIndividuals);
            MarkedIndividual ind = (MarkedIndividual)m;
            if (ind.names == null) continue;
            NAMES_CACHE.put(ind.names.getId(),
                ind.getId() + ";" + String.join(";", ind.names.getAllValues()).toLowerCase());
            NAMES_KEY_CACHE.put(ind.names.getId(),
                ind.getId() + ";" + String.join(";", ind.getNameKeys()).toLowerCase());
        }
        query.closeAll();
        return NAMES_CACHE;
    }

    // updates cache based upon this instance (assumes names has changed)
    public void refreshNamesCache() {
        if (names == null) return;
        if (NAMES_CACHE == null) return; // snh
        // an unpersisted MultiValue still has the default id (0); caching under
        // that shared key would pollute the cache (and a rollback would leave a
        // phantom name). callers must refresh again after persisting -- as
        // BulkImporter and EncounterPatchValidator do.
        if (names.getId() == 0) return;
        NAMES_CACHE.put(names.getId(),
            this.getId() + ";" + String.join(";", names.getAllValues()).toLowerCase());
    }

    // multiple ways to remove from cache
    public static void removeFromNamesCache(MarkedIndividual indiv) {
        if ((indiv == null) || (indiv.names == null) || (NAMES_CACHE == null)) return;
        removeFromNamesCache(indiv.names.getId());
    }

    public static void removeFromNamesCache(int namesId) {
        if (NAMES_CACHE == null) return;
        NAMES_CACHE.remove(namesId);
    }

    public void removeFromNamesCache() {
        if (this.names == null) return;
        removeFromNamesCache(this.names.getId());
    }

    // Need request to record which user did it
    // commits nothing itself: the caller commits the whole merge, or rolls all of it back
    public void mergeIndividual(MarkedIndividual other, String username, Shepherd myShepherd) {
        // first, since this is what can stop the merge
        mergeMemberships(other, myShepherd);
        for (Encounter enc : other.getEncounters()) {
            other.removeEncounter(enc);
            enc.setIndividual(this);
        }
        this.names.merge(other.getNames());
        this.setComments(getMergedComments(other, username));

        mergeRelationships(other, myShepherd);
        refreshDependentProperties();
        // merge moved every encounter from other -> this (per-encounter hooks already fired via
        // removeEncounter/setIndividual). Enqueue both individuals as a safety net; the indexing
        // queue dedups by id so this does not multiply work.
        this.enqueueAclReindex();
        if (other != null) other.enqueueAclReindex();
    }

    /**
     * Moves the other individual's memberships to this one. A social unit only reads the first
     * membership it finds for an individual, so when both are in the same unit only one can stay:
     * a matching one is dropped, and a different role or dates stops the merge.
     */
    private void mergeMemberships(MarkedIndividual other, Shepherd myShepherd) {
        List<String> conflicts = new ArrayList<String>();

        for (SocialUnit unit : myShepherd.getAllSocialUnitsForMarkedIndividual(other)) {
            for (Membership theirs : unit.getMembershipsForMarkedIndividual(other)) {
                List<Membership> ours = unit.getMembershipsForMarkedIndividual(this);
                if (ours.isEmpty()) {
                    theirs.setMarkedIndividual(this);
                } else if (ours.stream().anyMatch(our -> our.hasSameDetailsAs(theirs))) {
                    unit.getAllMembers().remove(theirs);
                    myShepherd.throwAwayMembership(theirs);
                } else if (!conflicts.contains(unit.getSocialUnitName())) {
                    conflicts.add(unit.getSocialUnitName());
                }
            }
        }
        if (!conflicts.isEmpty())
            throw new SocialDataConflictException("Can't merge " + other.getDisplayName() +
                    " into " + getDisplayName() +
                    ": their roles or dates differ in these social units: " +
                    String.join(", ", conflicts) +
                    ". Make the memberships match, or remove one, then merge again.");
        // any that no social unit lists
        for (Membership left : myShepherd.getAllMembershipsReferencing(other)) {
            MarkedIndividual member = left.getMarkedIndividual();
            if (member != null && member.getId().equals(other.getId())) {
                left.setMarkedIndividual(this);
            }
        }
    }

    /**
     * Moves the other individual's relationships to this one, dropping those that would tie this
     * individual to itself or repeat a relationship it already has.
     */
    private void mergeRelationships(MarkedIndividual other, Shepherd myShepherd) {
        List<Relationship> moving = myShepherd.getAllRelationshipsReferencing(other);
        List<Relationship> kept = myShepherd.getAllRelationshipsReferencing(this);

        kept.removeAll(moving);
        for (Relationship rel : moving) {
            MarkedIndividual end1 = mergedEndpoint(rel.getMarkedIndividualName1(),
                rel.getMarkedIndividual1(), other, myShepherd);
            MarkedIndividual end2 = mergedEndpoint(rel.getMarkedIndividualName2(),
                rel.getMarkedIndividual2(), other, myShepherd);
            if (end1 != null) rel.setIndividual1(end1);
            if (end2 != null) rel.setIndividual2(end2);
            boolean withItself = getId().equals(rel.getMarkedIndividualName1()) &&
                getId().equals(rel.getMarkedIndividualName2());
            if (withItself || kept.stream().anyMatch(rel::isEquivalentTo)) {
                myShepherd.getPM().deletePersistent(rel);
            } else {
                kept.add(rel);
            }
        }
    }

    // who one end of a relationship should point at once other is merged into this individual, or
    // null to leave that end alone. editing a relationship used to change the stored id but not
    // the object, so when they differ the stored id is the one a researcher picked
    private MarkedIndividual mergedEndpoint(String storedId, MarkedIndividual indiv,
        MarkedIndividual other, Shepherd myShepherd) {
        if (other.getId().equals(storedId)) return this;
        if (indiv == null || !other.getId().equals(indiv.getId())) return null;
        MarkedIndividual picked = (storedId == null) ? null : myShepherd.getMarkedIndividual(
            storedId);
        return (picked == null) ? this : picked;
    }

    public String getMergedComments(MarkedIndividual other, HttpServletRequest request,
        Shepherd myShepherd) {
        User user = myShepherd.getUser(request);
        String username = user.getDisplayName();

        return getMergedComments(other, username);
    }

    public String getMergedComments(MarkedIndividual other, String username) {
        String mergedComments = Util.stringExists(getComments()) ? getComments() : "";

        mergedComments += "<p>This individual merged with individual " + other.getIndividualID() +
            " (\"" + other.getDisplayName() + "\")";
        mergedComments += ", which had encounters: [<ul>";
        for (Encounter enc : other.getEncounters()) {
            mergedComments += "<li>" + enc.getCatalogNumber() + "</li>";
        }
        mergedComments += "</ul>]";

        mergedComments += "Merged on " + Util.prettyTimeStamp();
        if (username != null) mergedComments += " by " + username;
        else mergedComments += " No user was logged in.";
        if (Util.stringExists(other.getComments())) {
            mergedComments += "</p><p>Merged comments:";
            mergedComments += other.getComments();
        }
        mergedComments += "</p>";
        return mergedComments;
    }

    public void mergeAndThrowawayIndividual(MarkedIndividual other, String username,
        Shepherd myShepherd) {
        mergeIndividual(other, username, myShepherd);
        myShepherd.throwAwayMarkedIndividual(other);
    }

    /** Denormalized ACL union over member encounters; 0 encounters -> world-readable (matches the live gate). */
    public void writeAclFields(com.fasterxml.jackson.core.JsonGenerator jgen, Shepherd myShepherd)
    throws java.io.IOException {
        java.util.List<Encounter> encs = this.getEncounters();
        boolean pub = (encs == null) || encs.isEmpty(); // encounterless -> visible to anyone
        java.util.Set<String> submitters = new java.util.LinkedHashSet<String>();
        java.util.Set<String> viewers = new java.util.LinkedHashSet<String>();
        if (encs != null) {
            for (Encounter enc : encs) {
                org.json.JSONObject acl = enc.opensearchAclFields(myShepherd);
                if (acl.optBoolean("publiclyReadable", false)) pub = true;
                String sid = acl.optString("submitterUserId", null);
                if (sid != null) submitters.add(sid);
                org.json.JSONArray vu = acl.optJSONArray("viewUsers");
                if (vu != null) for (int i = 0; i < vu.length(); i++) viewers.add(vu.optString(i));
            }
        }
        jgen.writeBooleanField("publiclyReadable", pub);
        jgen.writeArrayFieldStart("submitterUserIds");
        for (String s : submitters) jgen.writeString(s);
        jgen.writeEndArray();
        jgen.writeArrayFieldStart("viewUsers");
        for (String v : viewers) jgen.writeString(v);
        jgen.writeEndArray();
    }

    public org.json.JSONObject opensearchMapping() {
        org.json.JSONObject map = super.opensearchMapping();
        org.json.JSONObject keywordType = new org.json.JSONObject("{\"type\": \"keyword\"}");

        org.json.JSONObject keywordNormalType = new org.json.JSONObject(
            "{\"type\": \"keyword\", \"normalizer\": \"wildbook_keyword_normalizer\"}");

        // "id" is done in Base
        map.put("sex", keywordType);
        map.put("taxonomy", keywordType);
        map.put("users", keywordType);
        map.put("encounterIds", keywordType);
        map.put("cooccurrenceIndividualIds", keywordType);

        // all case-insensitive keyword-ish types
        map.put("names", keywordNormalType);

        map.put("timeOfBirth", new org.json.JSONObject("{\"type\": \"date\"}"));
        map.put("timeOfDeath", new org.json.JSONObject("{\"type\": \"date\"}"));
        map.put("locationGeoPoints", new org.json.JSONObject("{\"type\": \"geo_point\"}"));

        map.put("nameMap", new org.json.JSONObject("{\"type\": \"nested\", \"dynamic\": false}"));
        map.put("socialUnits", new org.json.JSONObject("{\"type\": \"nested\"}"));
        map.put("relationships", new org.json.JSONObject("{\"type\": \"nested\"}"));
        map.put("cooccurrenceIndividualMap",
            new org.json.JSONObject("{\"type\": \"nested\", \"dynamic\": false}"));
        map.put("publiclyReadable", new org.json.JSONObject("{\"type\": \"boolean\"}"));
        map.put("submitterUserIds", keywordType);
        return map;
    }

    public void opensearchDocumentSerializer(JsonGenerator jgen, Shepherd myShepherd)
    throws IOException, JsonProcessingException {
        writeDocument(jgen, myShepherd, null);
    }

    private void writeDocument(JsonGenerator jgen, Shepherd myShepherd, IndividualApiView view)
    throws IOException {
        super.opensearchDocumentSerializer(jgen, myShepherd);
        boolean partial = view != null && view.partial;
        if (partial) {
            jgen.writeBooleanField("publiclyReadable",
                view.visible.stream().anyMatch(Encounter::isPubliclyReadable));
        } else {
            this.writeAclFields(jgen, myShepherd);
        }

        jgen.writeStringField("sex", this.getSex());
        jgen.writeStringField("displayName", this.getDisplayName());
        jgen.writeStringField("taxonomy", this.getTaxonomyString());
        if (this.getTimeOfBirth() > 0) {
            String birthTime = Util.getISO8601Date(new DateTime(this.getTimeOfBirth()).toString());
            jgen.writeStringField("timeOfBirth", birthTime);
        }
        if (this.getTimeofDeath() > 0) {
            String deathTime = Util.getISO8601Date(new DateTime(this.getTimeofDeath()).toString());
            jgen.writeStringField("timeOfDeath", deathTime);
        }
        if (this.getNames() != null) {
            jgen.writeArrayFieldStart("names");
            Set<String> names = this.getAllNamesList();
            if (names != null)
                for (String name : names) {
                    if (!Util.stringIsEmptyOrNull(name)) jgen.writeString(name);
                }
            jgen.writeEndArray();
            jgen.writeObjectFieldStart("nameMap");
            for (String key : this.getNames().getKeys()) {
                if (Util.stringIsEmptyOrNull(key)) continue;
                jgen.writeArrayFieldStart(key);
                Set<String> uniq = new HashSet<String>(this.getNames().getValuesByKey(key));
                uniq.remove("");
                uniq.remove(null);
                for (String nm : uniq) {
                    jgen.writeString(nm);
                }
                jgen.writeEndArray();
            }
            jgen.writeEndObject();
        }
        jgen.writeArrayFieldStart("socialUnits");
        for (SocialUnit su : myShepherd.getAllSocialUnitsForMarkedIndividual(this)) {
            jgen.writeStartObject();
            jgen.writeStringField("name", su.getSocialUnitName());
            JSONArray memIds = new JSONArray();
            JSONArray memNames = new JSONArray();
            Membership focal = null;
            for (Membership mem : su.getAllMembers()) {
                MarkedIndividual member = mem == null ? null : mem.getMarkedIndividual();
                if (member == null || (view != null && !view.includes(member))) continue;
                if (focal == null && getId().equals(member.getId())) focal = mem;
                memIds.put(member.getId());
                memNames.put(member.getDisplayName());
            }
            jgen.writeArrayFieldStart("memberIds");
            jgen.writeRawValue(memIds.toString());
            jgen.writeEndArray();
            jgen.writeArrayFieldStart("memberNames");
            jgen.writeRawValue(memNames.toString());
            jgen.writeEndArray();
            if (focal != null) {
                jgen.writeStringField("role", focal.getRole());
                jgen.writeStringField("startDate", focal.getStartDate());
                jgen.writeStringField("endDate", focal.getEndDate());
            }
            jgen.writeEndObject();
        }
        jgen.writeEndArray();
        jgen.writeArrayFieldStart("relationships");
        for (Relationship rel : myShepherd.getAllRelationshipsForMarkedIndividual(this.getId())) {
            MarkedIndividual partner = rel.getOtherMarkedIndividual(this);
            if (view != null && !view.includes(partner)) continue;
            jgen.writeStartObject();
            if (partner != null) {
                jgen.writeStringField("partnerName", partner.getDisplayName());
                jgen.writeStringField("partnerId", partner.getId());
                jgen.writeStringField("partnerRole", rel.getRoleFor(partner));
            }
            if (rel.getStartTime() > 0)
                jgen.writeStringField("startTime",
                    Util.getISO8601Date(new DateTime(rel.getStartTime()).toString()));
            if (rel.getEndTime() > 0)
                jgen.writeStringField("endTime",
                    Util.getISO8601Date(new DateTime(rel.getEndTime()).toString()));
            jgen.writeStringField("role", rel.getRoleFor(this));
            jgen.writeEndObject();
        }
        jgen.writeEndArray();
        if (partial) {
            // Totals, owner lists and locations describe the whole history. Omit them together.
            jgen.writeNumberField("numberEncounters", view.visible.size());
            jgen.writeArrayFieldStart("encounterIds");
            for (Encounter enc : view.visible) jgen.writeString(enc.getId());
            jgen.writeEndArray();
            return;
        }
        if (this.getNumEncounters() > 0) {
            Set<String> users = new HashSet<String>();
            Set<String> encIds = new HashSet<String>();
            jgen.writeNumberField("numberEncounters", this.getNumEncounters());
            Set<String> occIds = new HashSet<String>();
            List<Double> dlats = new ArrayList<Double>();
            List<Double> dlons = new ArrayList<Double>();
            Map<MarkedIndividual, Integer> coMap = new HashMap<MarkedIndividual, Integer>();
            int numMAs = 0;
            for (Encounter enc : this.encounters) {
                encIds.add(enc.getId());
                numMAs += enc.numAnnotations();
                users.addAll(enc.getAllSubmitterIds(myShepherd));
                Occurrence occ = enc.getOccurrence(myShepherd);
                if (occ != null) {
                    occIds.add(occ.getId());
                    Set<MarkedIndividual> coIndivs = view == null ? occ.getMarkedIndividuals(this) :
                        view.cooccurring(occ);
                    for (MarkedIndividual coInd : coIndivs) {
                        if (!coMap.containsKey(coInd)) {
                            coMap.put(coInd, 1);
                        } else {
                            coMap.put(coInd, coMap.get(coInd) + 1);
                        }
                    }
                }
                Double dlat = enc.getDecimalLatitudeAsDouble();
                Double dlon = enc.getDecimalLongitudeAsDouble();
                if (Util.isValidDecimalLatitude(dlat) && Util.isValidDecimalLongitude(dlon)) {
                    dlats.add(dlat);
                    dlons.add(dlon);
                }
            }
            // json is a quick hacky way to write out using writeRawValue()
            // JSONArray coNamesArr = new JSONArray(); TODO unsure how names should be used in index???
            org.json.JSONObject coMapJ = new org.json.JSONObject();
            jgen.writeArrayFieldStart("cooccurrenceIndividualIds");
            for (MarkedIndividual ind : coMap.keySet()) {
                jgen.writeString(ind.getId());
                coMapJ.put(ind.getId(), coMap.get(ind));
            }
            jgen.writeEndArray();
            jgen.writeFieldName("cooccurrenceIndividualMap");
            jgen.writeRawValue(coMapJ.toString());
            jgen.writeNumberField("numberMediaAssets", numMAs);

            jgen.writeArrayFieldStart("locationGeoPoints");
            for (int i = 0; i < dlats.size(); i++) {
                jgen.writeStartObject();
                jgen.writeNumberField("lat", dlats.get(i));
                jgen.writeNumberField("lon", dlons.get(i));
                jgen.writeEndObject();
            }
            jgen.writeEndArray();

            jgen.writeNumberField("numberOccurrences", occIds.size());
            jgen.writeArrayFieldStart("users");
            for (String uid : users) {
                jgen.writeString(uid);
            }
            jgen.writeEndArray();
            jgen.writeArrayFieldStart("encounterIds");
            for (String eid : encIds) {
                jgen.writeString(eid);
            }
            jgen.writeEndArray();
        } else {
            jgen.writeNumberField("numberEncounters", 0);
            jgen.writeNumberField("numberOccurrences", 0);
            jgen.writeNumberField("numberMediaAssets", 0);
        }
    }

    public void opensearchIndexDeep()
    throws IOException {
        this.opensearchIndex();

        final String indivId = this.getId();
        ExecutorService executor = Executors.newFixedThreadPool(4);
        Runnable rn = new Runnable() {
            public void run() {
                Shepherd bgShepherd = new Shepherd("context0");
                bgShepherd.setAction("MarkedIndividual.opensearchIndexDeep_" + indivId);
                bgShepherd.beginDBTransaction();
                try {
                    MarkedIndividual indiv = bgShepherd.getMarkedIndividual(indivId);
                    if ((indiv == null) || (indiv.getEncounters() == null)) {
                        // bgShepherd.rollbackAndClose();
                        executor.shutdown();
                        return;
                    }
                    int total = indiv.getNumEncounters();
                    int ct = 0;
                    for (Encounter enc : indiv.getEncounters()) {
                        ct++;
                        System.out.println("opensearchIndexDeep() background indexing enc " +
                            enc.getId() + " via indiv " + indivId + " [" + ct + "/" + total + "]");
                        try {
                            enc.opensearchIndex();
                        } catch (Exception ex) {
                            System.out.println("opensearchIndexDeep() background indexing " +
                                enc.getId() + " FAILED: " + ex.toString());
                            ex.printStackTrace();
                        }
                    }
                } catch (Exception e) {
                    System.out.println("opensearchIndexDeep() backgrounding MarkedIndividual " +
                        indivId + " hit an exception.");
                    e.printStackTrace();
                } finally {
                    bgShepherd.rollbackAndClose();
                }
                System.out.println("opensearchIndexDeep() backgrounding MarkedIndividual " +
                    indivId + " finished.");
                executor.shutdown();
            }
        };
        System.out.println("opensearchIndexDeep() begin backgrounding " + this.getNumEncounters() +
            " encs for " + this);
        executor.execute(rn);
        System.out.println("opensearchIndexDeep() [foreground] finished for MarkedIndividual " +
            indivId);
    }

    public String toString() {
        return new ToStringBuilder(this)
                   .append("individualID", individualID)
                   .append("species", getGenusSpecies())
                   .append("names", getNames())
                   .append("sex", getSex())
                   .append("numEncounters", numberEncounters)
                   .append("numLocations", numberLocations)
                   .toString();
    }

    @Override public Base getById(Shepherd myShepherd, String id) {
        return myShepherd.getMarkedIndividual(id);
    }

    @Override public long getVersion() {
        return version;
    }

    public long setVersion() {
        version = System.currentTimeMillis();
        return version;
    }

    @Override public String getAllVersionsSql() {
        return
                "SELECT \"INDIVIDUALID\", \"VERSION\" AS version FROM \"MARKEDINDIVIDUAL\" ORDER BY version";
    }
}
