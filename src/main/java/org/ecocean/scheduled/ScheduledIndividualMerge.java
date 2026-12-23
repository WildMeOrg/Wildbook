package org.ecocean.scheduled;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.shepherd.core.Shepherd;

public class ScheduledIndividualMerge extends WildbookScheduledTask {
    private static final long serialVersionUID = 1L;

    private MarkedIndividual primaryIndividual = null;
    private MarkedIndividual secondaryIndividual = null;
    // participant names, with Boolean list of denied state in position 0, ignored state in position 1.
    private HashMap<String, ArrayList<Boolean> > participantsDeniedIgnored = new HashMap<>();

    private List<String> participants = new ArrayList<>();

    // encounters without an individual, to give to the primary individual when the merge runs. ids,
    // so that an encounter can still be deleted while the merge waits. null on older rows
    private List<String> encounterIdsToAssign = new ArrayList<>();

    public ScheduledIndividualMerge() {}

    public ScheduledIndividualMerge(MarkedIndividual primaryIndividual,
        MarkedIndividual secondaryIndividual, long executionTime, String initiatorName) {
        this.scheduledTaskType = "ScheduledIndividualMerge";
        this.taskScheduledExecutionTimeLong = executionTime;
        this.primaryIndividual = primaryIndividual;
        this.secondaryIndividual = secondaryIndividual;
        this.initiatorName = initiatorName;
        this.setParticipants();
    }

    @Override public void execute() {
        System.out.println(
            "[WARN]: WildbookScheduledTask.execute() was called without proper arguments for task type "
            + this.scheduledTaskType + ". Failed.");
    }

    
    @Override public void execute(Shepherd myShepherd) {
        try {

            mergeIndividuals(primaryIndividual, secondaryIndividual, myShepherd);
            this.setTaskComplete();
            myShepherd.updateDBTransaction();
            
        } catch (Exception e) {
            this.setTaskIncomplete();
            //rollback this Shepherd to unwind this task and re-open the Shepherd in case it is being reused by a subsequent Task
            myShepherd.rollbackDBTransaction();
            myShepherd.beginDBTransaction();
            e.printStackTrace();
        }

    }

    private void mergeIndividuals(MarkedIndividual primaryIndividual,
        MarkedIndividual secondaryIndividual, Shepherd myShepherd) {
        if (primaryIndividual == null || secondaryIndividual == null) {
            System.out.println(
                "[ERROR]: Could not perform automatic mergeIndividuals action with ScheduledIndividualMerge due to null candidate individual.");
            return;
        }
        System.out.println(
            "MergeIndividual task is within execution time. Trying to merge individuals.");
        if (encounterIdsToAssign != null) {
            for (String encId : encounterIdsToAssign) {
                Encounter enc = myShepherd.getEncounter(encId);
                // it may have been deleted, or named, while the merge waited
                if ((enc != null) && !enc.hasMarkedIndividual())
                    enc.setIndividual(primaryIndividual);
            }
        }
        primaryIndividual.mergeIndividual(secondaryIndividual, initiatorName, myShepherd);
        // throwAwayMarkedIndividual deletes the scheduled merges that still point at the
        // individual, so this task lets go of it first. execute() commits the null, the delete
        // and the completed state together with the rest of the merge, and rolls all of it back
        // if anything here throws. a failed task keeps its secondary individual, so the next run
        // retries it
        this.secondaryIndividual = null;
        myShepherd.throwAwayMarkedIndividual(secondaryIndividual);
    }

    private void setParticipants() {
        if (primaryIndividual != null && secondaryIndividual != null) {
            ArrayList<String> primaryIndividualUsernames = primaryIndividual.getAllAssignedUsers();
            ArrayList<String> secondaryIndividualUsernames =
                secondaryIndividual.getAllAssignedUsers();
            List<String> usernameMasterList = new ArrayList<>();
            if (primaryIndividualUsernames != null) {
                usernameMasterList.addAll(primaryIndividualUsernames);
            }
            if (secondaryIndividualUsernames != null) {
                usernameMasterList.addAll(secondaryIndividualUsernames);
            }
            for (String username : usernameMasterList) addParticipant(username);
            System.out.println("List of Scheduled merge participants: " +
                Arrays.toString(participants.toArray()));
        } else {
            System.out.println(
                "You cannot set participants on an IndividualMerge task that doesn't have two MarkedIndividuals.");
        }
    }

    /** Call before storing the merge. The owners of these encounters can object to it as well. */
    public void setEncountersToAssign(List<Encounter> encounters) {
        for (Encounter enc : encounters) {
            encounterIdsToAssign.add(enc.getId());
            String owner = enc.getAssignedUsername();
            if (owner != null) addParticipant(owner);
        }
    }

    private void addParticipant(String username) {
        participants.add(username);
        // on instantiation, no one has denied the action (first) or ignored it (second)
        participantsDeniedIgnored.put(username,
            new ArrayList<>(Arrays.asList(Boolean.FALSE, Boolean.FALSE)));
    }

    public List<String> getParticipantUsernames() {
        return participants;
    }

    public void setTaskDeniedStateForUser(String username, boolean denied) {
        ArrayList<Boolean> stateForUser = participantsDeniedIgnored.get(username);

        if (stateForUser != null) {
            stateForUser.add(0, denied);
        }
        participantsDeniedIgnored.put(username, stateForUser);
        System.out.println("setTaskDeniedStateForUser:participantsDeniedIgnored:"+participantsDeniedIgnored.toString());
    }

    public void setTaskIgnoredStateForUser(String username, boolean ignored) {
        ArrayList<Boolean> stateForUser = participantsDeniedIgnored.get(username);

        if (stateForUser != null) {
            stateForUser.add(1, ignored);
        }
        
        participantsDeniedIgnored.put(username, stateForUser);
        System.out.println("setTaskIgnoredStateForUser:participantsDeniedIgnored:"+participantsDeniedIgnored.toString());
    }

    public boolean deniedByUser(String username) {
        List<Boolean> stateForUser = participantsDeniedIgnored.get(username);

        if (stateForUser != null && stateForUser.get(0)) { 
        	return true;
        }
        
        return false;
    }

    public boolean ignoredByUser(String username) {
    	
    	System.out.println("ignoredByUser: Participants: "+participants.toString());
    	System.out.println("ignoredByUser: Participants that denied: "+participantsDeniedIgnored.toString());
    	
        List<Boolean> stateForUser = participantsDeniedIgnored.get(username);

        if (stateForUser != null && stateForUser.get(1)) { 
        	return true;
        }
        
        return false;
    }

    public String getUsernameThatDeniedMerge() {
    	
    	System.out.println("getUsernameThatDeniedMerge(): Participants: "+participants.toString());
    	System.out.println("getUsernameThatDeniedMerge():Participants that denied: "+participantsDeniedIgnored.toString());
    	
        for (String participant : participants) {
            if (participantsDeniedIgnored.get(participant) != null &&
                participantsDeniedIgnored.get(participant).get(0)) {
            	System.out.println("...was denied by: "+participant);
                return participant;
            }
        }
        System.out.println("...returning null.");
        return null;
    }

    public boolean isDenied() {
    	System.out.println("isDenied: Participants: "+participants.toString());
    	System.out.println("isDenied: Participants that denied: "+participantsDeniedIgnored.toString());
    	
        return getUsernameThatDeniedMerge() != null;
    }

    public boolean isUserParticipent(String username) {
        return participants.contains(username);
    }

    public MarkedIndividual getPrimaryIndividual() {
        return primaryIndividual;
    }

    public MarkedIndividual getSecondaryIndividual() {
        return secondaryIndividual;
    }
}
