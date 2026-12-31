package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Vector;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * Encounter alternate IDs (otherCatalogNumbers) are indexed on the individual so the header
 * quicksearch can find it (issue #1452). Covers the values put on the individual doc and the
 * reindex that keeps them current when an encounter's alternate ID changes.
 */
class EncounterAlternateIdIndexTest {

    // OpenSearch.skipAutoIndexing reads the host filesystem; stub it like ChildReindexTriggerTest
    private static MockedStatic<OpenSearch> mockNoGlobalSkip() {
        MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        os.when(OpenSearch::skipAutoIndexing).thenReturn(false);
        return os;
    }

    private static Encounter encWithAltId(String alt) {
        Encounter enc = mock(Encounter.class);
        when(enc.getAlternateID()).thenReturn(alt);
        return enc;
    }

    // sets Encounter.individual directly, so no setIndividual() reindex is enqueued
    private static void setIndividualField(Encounter enc, MarkedIndividual indiv) throws Exception {
        Field f = Encounter.class.getDeclaredField("individual");
        f.setAccessible(true);
        f.set(enc, indiv);
    }

    @Test void encounterAlternateIDs_splitTrimAndDedup() {
        MarkedIndividual mi = spy(new MarkedIndividual());
        doReturn(new Vector<Encounter>(Arrays.asList(
            encWithAltId("PHS-12"),
            encWithAltId(" IFAW:fluffy ; PHS-12, b7 "),
            encWithAltId(""),
            encWithAltId(null)))).when(mi).getEncounters();

        assertEquals(new HashSet<String>(Arrays.asList("PHS-12", "IFAW:fluffy", "b7")),
            mi.getEncounterAlternateIDs());
    }

    @Test void encounterAlternateIDs_emptyWithoutEncounters() {
        MarkedIndividual mi = spy(new MarkedIndividual());
        doReturn(new Vector<Encounter>()).when(mi).getEncounters();
        assertEquals(new HashSet<String>(), mi.getEncounterAlternateIDs());
    }

    @Test void changingAlternateId_reindexesEncounterAndItsIndividual() throws Exception {
        Encounter enc = spy(new Encounter());
        enc.setSkipAutoIndexing(false);
        enc.setCatalogNumber("enc-alt");
        setIndividualField(enc, mock(MarkedIndividual.class));

        IndexingManager im = mock(IndexingManager.class);
        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockNoGlobalSkip()) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            enc.setOtherCatalogNumbers("PHS-12");
            enc.setOtherCatalogNumbers("PHS-12"); // unchanged: no second reindex
            enc.setAlternateID("PHS-13"); // the alias goes through the same path
        }
        // deep encounter reindex, which refreshes its individual
        verify(im, times(2)).addIndexingQueueEntry(eq("enc-alt"), eq(Encounter.class), eq(false));
        assertEquals("PHS-13", enc.getAlternateID());
    }

    @Test void alternateIdOnUnassignedEncounter_noReindex() throws Exception {
        Encounter enc = spy(new Encounter());
        enc.setSkipAutoIndexing(false);
        enc.setCatalogNumber("enc-loose");

        IndexingManager im = mock(IndexingManager.class);
        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockNoGlobalSkip()) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            enc.setOtherCatalogNumbers("PHS-12");
        }
        verify(im, never()).addIndexingQueueEntry(any(Base.class), anyBoolean());
        verify(im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
    }

    @Test void alternateIdWithSkipAutoIndexing_noReindex() throws Exception {
        Encounter enc = spy(new Encounter());
        enc.setSkipAutoIndexing(true); // bulk import sets this
        enc.setCatalogNumber("enc-skip");
        setIndividualField(enc, mock(MarkedIndividual.class));

        IndexingManager im = mock(IndexingManager.class);
        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockNoGlobalSkip()) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            enc.setOtherCatalogNumbers("PHS-12");
        }
        verify(im, never()).addIndexingQueueEntry(any(Base.class), anyBoolean());
        verify(im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
    }
}
