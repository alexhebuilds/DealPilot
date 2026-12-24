package com.hmdp.controller;

import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FavoriteControllerTest {
    final JdbcTemplate db = mock(JdbcTemplate.class);
    final FavoriteController controller = new FavoriteController(db);

    @AfterEach void clear() { UserHolder.removeUser(); }

    @Test void requiresLogin() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.list(1));
        verifyNoInteractions(db);
    }

    @Test void scopesOperationsToCurrentUser() {
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        assertFalse(controller.list(0).getSuccess());
        assertFalse(controller.add(0).getSuccess());
        verifyNoInteractions(db);
        controller.list(2);
        verify(db).queryForList(contains("f.user_id = ?"),eq(42L),eq(10));
        controller.remove(7);
        controller.remove(7);
        verify(db,times(2)).update(contains("user_id = ? AND shop_id = ?"),eq(42L),eq(7L));
        when(db.queryForObject(anyString(),eq(Integer.class),eq(42L),eq(7L))).thenReturn(1);
        assertTrue(controller.add(7).getSuccess());
        verify(db).update(contains("ON DUPLICATE KEY UPDATE"),eq(42L),eq(7L));
        user.setId(43L);
        assertEquals(false,controller.status(7).getData());
        assertFalse(controller.add(7).getSuccess());
    }
}
