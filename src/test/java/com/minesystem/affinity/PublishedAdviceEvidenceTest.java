package com.minesystem.affinity;

import com.minesystem.goals.*;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PublishedAdviceEvidenceTest {
    static Quest quest() {
        Quest q = new Quest("q","收集材料","", "ai", "");
        q.goalId="node"; q.goalSetId="line";
        q.steps.add(new Step("s",Step.CRAFT,"minecraft:torch",1,"制作火把")); return q;
    }
    @Test void aiSourceAndEnumAloneCannotProveAdvice(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile()); Quest q=quest();
        q.affinityOrigin=Quest.AffinityOrigin.COMPANION_CONFIRMED; q.doneAt=10;
        assertEquals(AffinityPolicy.Status.NO_CHANGE,QuestStore.recordCompletionEvidence(state,q).status());
        assertEquals(0,state.affinity().get(Affinity.TRUST));
    }
    @Test void ordinaryUserTurnAndAbortedProactiveTurnCannotConfirmQuest(@TempDir Path root) {
        CompanionState state=CompanionState.load(root.toFile()); Quest q=quest();
        try (var publication=AdvicePublication.begin(state,false)) {
            assertFalse(AdvicePublication.questCreated(state,q));
            assertEquals("回复",publication.appendTo("回复"));
            assertTrue(publication.published(state,10));
        }
        try (var publication=AdvicePublication.begin(state,true)) {
            assertTrue(AdvicePublication.questCreated(state,q));
            assertTrue(publication.appendTo("回复").contains(q.title));
        }
        q.doneAt=20;
        assertFalse(state.publishedAdviceEvidence().confirmsQuest(state.affinityOwnerKey(),q));
    }
    @Test void publishedProactiveCreationSurvivesReloadAndAwardsOnce(@TempDir Path root) {
        CompanionState state=CompanionState.load(root.toFile()); Quest q=quest();
        try (var publication=AdvicePublication.begin(state,true)) {
            assertTrue(AdvicePublication.questCreated(state,q));
            String actualPublishedText=publication.appendTo("一起试试。");
            assertTrue(actualPublishedText.contains("我建议你试试任务"));
            assertTrue(publication.published(state,10));
            assertFalse(publication.published(state,11));
        }
        q.doneAt=20; q.steps.get(0).status=Step.DONE;
        CompanionState loaded=CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.APPLIED,QuestStore.recordCompletionEvidence(loaded,q).status());
        assertEquals(AffinityPolicy.Status.DUPLICATE,QuestStore.recordCompletionEvidence(loaded,q).status());
        assertEquals(1,loaded.affinity().get(Affinity.TRUST));
    }
    @Test void changedDefinitionEarlierCompletionAndOtherOwnerAreRejected(@TempDir Path root) {
        CompanionState state=CompanionState.load(root.toFile()); Quest q=quest();
        state.publishedAdviceEvidence().questPublished(state.affinityOwnerKey(),q,"p",10);
        q.steps.get(0).status=Step.DONE;
        q.doneAt=9; assertFalse(state.publishedAdviceEvidence().confirmsQuest(state.affinityOwnerKey(),q));
        q.doneAt=11; assertTrue(state.publishedAdviceEvidence().confirmsQuest(state.affinityOwnerKey(),q));
        assertFalse(state.publishedAdviceEvidence().confirmsQuest("another-owner",q));
        q.steps.get(0).target="minecraft:diamond";
        assertFalse(state.publishedAdviceEvidence().confirmsQuest(state.affinityOwnerKey(),q));
    }
    @Test void publicationSwitchAndReadOnlySaveFailClosed(@TempDir Path root) {
        CompanionState state=CompanionState.load(root.resolve("a").toFile());
        CompanionState other=CompanionState.load(root.resolve("b").toFile());
        Quest q=quest();
        try(var publication=AdvicePublication.begin(state,true)) {
            AdvicePublication.questCreated(state,q); assertFalse(publication.published(other,10));
        }
        assertTrue(state.saveMeta());
        CompanionState readOnly=CompanionState.loadReadOnly(root.resolve("a").toFile(),"a","observer");
        try(var publication=AdvicePublication.begin(readOnly,true)) {
            AdvicePublication.questCreated(readOnly,q); assertFalse(publication.published(readOnly,10));
        }
        q.doneAt=20;
        assertFalse(readOnly.publishedAdviceEvidence().confirmsQuest(readOnly.affinityOwnerKey(),q));
    }
    @Test void branchReceiptIsBoundToOwnerSetAndGroupAndConsumedOnAgreement() {
        PublishedAdviceEvidence e=new PublishedAdviceEvidence();
        e.goalPublished("owner","set","left","fork","publication",10);
        assertTrue(e.branchChoice("other","set","fork","right",20).isEmpty());
        assertTrue(e.branchChoice("owner","other-set","fork","right",20).isEmpty());
        assertTrue(e.branchChoice("owner","set","other-group","right",20).isEmpty());
        assertTrue(e.branchChoice("owner","set","fork","right",9).isEmpty());
        assertTrue(e.branchChoice("owner","set","fork","left",20).isEmpty());
        assertTrue(e.branchChoice("owner","set","fork","right",21).isEmpty());
    }
    @Test void firstDifferentChoiceAndOtherLineShareOnePublicationFact() {
        PublishedAdviceEvidence e=new PublishedAdviceEvidence();
        e.goalPublished("owner","set","left","fork","publication",10);
        AffinityEvent branch=e.branchChoice("owner","set","fork","right",20).orElseThrow();
        AffinityEvent line=e.goalAdvanced("owner","different-set",21).orElseThrow();
        assertEquals(branch.eventId(),line.eventId());
        assertTrue(e.branchChoice("owner","set","fork","third",22).isEmpty());
        assertTrue(e.goalAdvanced("owner","third-set",22).isEmpty());
    }
    @Test void cappedDeviationIsConsumedButSaveFailureRestoresReceipt(@TempDir Path root) {
        CompanionState state=CompanionState.load(root.toFile());
        GoalSet set=new GoalSet();set.id="set";BaseGoal node=new BaseGoal();node.id="right";node.branch="fork";set.nodes.add(node);
        state.publishedAdviceEvidence().goalPublished(state.affinityOwnerKey(),"set","left","fork","p",10);
        assertTrue(state.saveMeta());
        CompanionState readOnly=CompanionState.loadReadOnly(root.toFile(),root.getFileName().toString(),"observer");
        var before=readOnly.publishedAdviceEvidence().toJson();
        assertFalse(GoalAffinityEvidence.branchChosen(readOnly,set,"fork","right"));
        assertEquals(before,readOnly.publishedAdviceEvidence().toJson());
        assertEquals(0,readOnly.affinity().get(Affinity.CURIOSITY));
        AffinityPolicy.apply(state,new AffinityEvent("quota",AffinityPolicy.SOURCE_GAMEPLAY,Affinity.CURIOSITY,3,"fact"));
        assertTrue(GoalAffinityEvidence.branchChosen(state,set,"fork","right"));
        CompanionState loaded=CompanionState.load(root.toFile());
        assertTrue(loaded.affinityLog().containsRejectedEvent("advice:deviation:p",Affinity.CURIOSITY));
        assertTrue(loaded.publishedAdviceEvidence().branchChoice(loaded.affinityOwnerKey(),"set","fork","right",30).isEmpty());
    }
    @Test void ledgerIsBoundedAndContainsNoPrivateDialogue() {
        PublishedAdviceEvidence e=new PublishedAdviceEvidence();
        for(int i=0;i<200;i++) {Quest q=quest();q.id="q"+i;e.questPublished("owner",q,"p"+i,10);}
        assertEquals(PublishedAdviceEvidence.MAX_QUESTS,e.toJson().getAsJsonArray("quests").size());
        assertFalse(e.toJson().toString().contains("收集材料"));
        PublishedAdviceEvidence loaded=new PublishedAdviceEvidence();loaded.restore(e.toJson());
        assertEquals(e.toJson(),loaded.toJson());
    }
}
