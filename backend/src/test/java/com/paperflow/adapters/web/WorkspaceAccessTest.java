package com.paperflow.adapters.web;

import com.paperflow.account.Accounts;
import com.paperflow.account.model.AccountAccess;
import com.paperflow.account.model.Permission;
import com.paperflow.audit.AuditLog;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class WorkspaceAccessTest {
    @Test
    void reusesTheAccountWithinARequestAndRechecksCredentialAndPermissionChangesOnLaterRequests() {
        Accounts accounts = mock(Accounts.class);
        var access = new WorkspaceAccess(accounts, mock(AuditLog.class));
        var principal = new SessionPrincipal("reader", new Accounts.Credentials("hash", true, false, 4));
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, Set.of());
        var request = new MockHttpServletRequest();
        var require = access.require(Permission.PAPER_READ);
        var active = account(true, false, 4);
        when(accounts.access("reader")).thenReturn(active);
        require.check(() -> authentication, new RequestAuthorizationContext(request));
        assertThat(access.current(authentication, request)).isSameAs(active);
        verify(accounts, times(1)).access("reader");

        when(accounts.access("reader")).thenReturn(account(true, true, 4));
        assertThatThrownBy(() -> require.check(() -> authentication, new RequestAuthorizationContext(new MockHttpServletRequest())))
                .isInstanceOf(WorkspaceAccess.Denied.class).hasMessage("请先设置个人密码");
        when(accounts.access("reader")).thenReturn(account(true, false, 5), account(false, false, 4));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> access.current(authentication, new MockHttpServletRequest()))
                    .isInstanceOf(InsufficientAuthenticationException.class);
        }
    }

    private AccountAccess account(boolean enabled, boolean mustChangePassword, long version) {
        return new AccountAccess("reader", "Reader", "READ_ONLY", enabled, mustChangePassword,
                version, Set.of(Permission.PAPER_READ));
    }
}
