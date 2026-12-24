package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreferenceTest {
    final Catalog catalog=mock(Catalog.class);
    final ShoppingGuide guide=mock(ShoppingGuide.class);
    GuideApplication restart() { return new GuideApplication(guide,catalog,new ObjectMapper()); }

    String ask(GuideApplication app,String token,UUID id,String question) throws Exception {
        var out=new ByteArrayOutputStream();
        app.chat(token,new GuideApplication.Question(question,id)).getBody().writeTo(out);
        return out.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test void restoreOnlySavedPreferencesForSameSessionAndIdentity() throws Exception {
        var id=UUID.randomUUID();
        String token=UUID.randomUUID().toString();
        when(catalog.authenticated(anyString())).thenReturn(true);
        when(guide.reply(anyString(),any(),any())).thenReturn("ok");
        var app=restart();
        ask(app,token,id,"2人预算100元");
        ask(app,token,id,"改成4人预算300元");
        verify(catalog,never()).preferences(any(),any(),eq("保存偏好"),any());
        ask(app,token,id,"保存偏好");
        verify(catalog).preferences(token,id,"保存偏好","4人|300元");
        when(catalog.preferences(token,id,"读取","")).thenReturn("4人|300元");
        app=restart();
        assertTrue(ask(app,token,id,"查看偏好").contains("4人 / 300元"));
        assertFalse(ask(app,token,UUID.randomUUID(),"查看偏好").contains("300元"));
        assertFalse(ask(app,"other",id,"查看偏好").contains("300元"));
        ask(app,token,id,"清除偏好");
        verify(catalog).preferences(token,id,"清除偏好","");
    }
}
