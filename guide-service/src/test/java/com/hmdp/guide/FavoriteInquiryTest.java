package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FavoriteInquiryTest {
    @Test void staysPrivate() throws Exception {
        var guide = mock(ShoppingGuide.class);
        var catalog = mock(Catalog.class);
        var mapper = new ObjectMapper();
        var app = new GuideApplication(guide,catalog,mapper);
        String token = UUID.randomUUID().toString().replace("-","");
        when(catalog.authenticated(token)).thenReturn(true);
        when(catalog.favorites(token,1)).thenReturn(mapper.readTree("[{\"id\":7,\"name\":\"小店\"}]"));
        when(catalog.favorites(token,2)).thenReturn(mapper.createArrayNode());
        when(catalog.favorites(token,3)).thenThrow(new IllegalStateException(token));
        for (String[] pair : new String[][]{{"我的收藏","小店"},{"查看我的收藏第2页","没有"},{"我的收藏第3页","暂时"},{"帮我收藏这家店","详情页"},{"查别人的收藏","本人"}}) {
            var output = new ByteArrayOutputStream();
            app.chat(token,new GuideApplication.Question(pair[0],UUID.randomUUID())).getBody().writeTo(output);
            String events = output.toString(StandardCharsets.UTF_8);
            assertTrue(events.contains(pair[1]));
            assertFalse(events.contains(token));
        }
        verify(catalog,times(3)).favorites(eq(token),anyInt());
        verifyNoInteractions(guide);
    }
}
