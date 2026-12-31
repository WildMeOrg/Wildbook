package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.jdo.PersistenceManagerFactory;
import javax.servlet.ReadListener;
import javax.servlet.RequestDispatcher;
import javax.servlet.ServletContext;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.IAJsonProperties;
import org.ecocean.media.AssetStore;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdPMF;
import org.ecocean.Util;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class EncounterFormFieldsTest {
    @Test void encounterNumberIsAlwaysGenerated() throws Exception {
        for (String field : new String[] { "catalogNumber", "social_files_id" }) {
            assertTrue(Util.isUUID(submitField(field, "lab-1", false).getCatalogNumber()), field);
        }
    }

    // Exercise the real multipart parser and capture the encounter passed to persistence.
    private Encounter submit(String species, boolean expectWarning) throws Exception {
        return submitField("genusSpecies", species, expectWarning);
    }

    private Encounter submitField(String field, String value, boolean expectWarning)
    throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        ServletContext context = mock(ServletContext.class);
        RequestDispatcher confirmation = mock(RequestDispatcher.class);
        when(context.getRequestDispatcher(startsWith("/confirmSubmit.jsp?number=")))
            .thenReturn(confirmation);
        when(context.getRealPath("/")).thenReturn("/tmp/example/wildbook");
        when(request.getServerName()).thenReturn("localhost");
        when(request.getSession(true)).thenReturn(mock(HttpSession.class));
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        when(request.getMethod()).thenReturn("POST");
        when(request.getContentType()).thenReturn("multipart/form-data; boundary=boundary");
        byte[] body = ("--boundary\r\nContent-Disposition: form-data; name=\"" + field + "\"\r\n\r\n"
            + value + "\r\n--boundary--\r\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream input = new ByteArrayInputStream(body);
        when(request.getContentLength()).thenReturn(body.length);
        when(request.getInputStream()).thenReturn(new ServletInputStream() {
            public int read() { return input.read(); }
            public boolean isFinished() { return input.available() == 0; }
            public boolean isReady() { return true; }
            public void setReadListener(ReadListener listener) {}
        });

        PersistenceManagerFactory pmf = mock(PersistenceManagerFactory.class, RETURNS_DEEP_STUBS);
        IAJsonProperties ia = mock(IAJsonProperties.class);
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class);
        MockedStatic<AssetStore> assets = mockStatic(AssetStore.class);
        MockedStatic<IAJsonProperties> iaConfig = mockStatic(IAJsonProperties.class);
        MockedStatic<ShepherdPMF> factory = mockStatic(ShepherdPMF.class);
        MockedConstruction<Shepherd> shepherds = mockConstruction(Shepherd.class, (sh, ctx) -> {
            when(sh.getAllTaxonomyNames()).thenReturn(List.of("Megaptera novaeangliae"));
            when(sh.storeNewEncounter(any(Encounter.class), anyString())).thenReturn("stored");
        })) {
            factory.when(() -> ShepherdPMF.getPMF(anyString())).thenReturn(pmf);
            iaConfig.when(IAJsonProperties::iaConfig).thenReturn(ia);
            EncounterForm form = new EncounterForm() {
                @Override public ServletContext getServletContext() { return context; }
            };
            form.doPost(request, response);

            ArgumentCaptor<Encounter> saved = ArgumentCaptor.forClass(Encounter.class);
            verify(shepherds.constructed().get(0)).storeNewEncounter(saved.capture(), anyString());
            verify(request, times(expectWarning ? 1 : 0)).setAttribute("taxonomyNotSaved", Boolean.TRUE);
            verify(confirmation).forward(request, response);
            return saved.getValue();
        }
    }
}
