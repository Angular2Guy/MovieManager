/*    Copyright 2019 Sven Loesekann
   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at
       http://www.apache.org/licenses/LICENSE-2.0
   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
 */
package ch.xxx.moviemanager.usecase.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import ch.xxx.moviemanager.domain.common.Role;
import ch.xxx.moviemanager.domain.exceptions.AuthenticationException;
import ch.xxx.moviemanager.domain.model.entity.RevokedToken;
import ch.xxx.moviemanager.domain.utils.JwtUtils;
import ch.xxx.moviemanager.domain.utils.TokenSubjectRole;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.WeakKeyException;

public class JwtTokenServiceTest {
	private static final String SECRET = Base64.getUrlEncoder().withoutPadding()
			.encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
	private static final long VALIDITY_IN_MILLISECONDS = 60_000L;
	private static final String USERNAME = "TestUser";

	private JwtTokenService jwtTokenService;

	@BeforeEach
	public void init() {
		this.jwtTokenService = new JwtTokenService();
		ReflectionTestUtils.setField(this.jwtTokenService, "secretKey", SECRET);
		ReflectionTestUtils.setField(this.jwtTokenService, "validityInMilliseconds", VALIDITY_IN_MILLISECONDS);
		this.jwtTokenService.init();
	}

	@Test
	public void initRejectsInvalidBase64Secret() {
		JwtTokenService service = new JwtTokenService();
		ReflectionTestUtils.setField(service, "secretKey", "%");

		assertThrows(IllegalArgumentException.class, service::init);
	}

	@Test
	public void initRejectsTooShortSecret() {
		JwtTokenService service = new JwtTokenService();
		String shortSecret = Base64.getUrlEncoder().withoutPadding()
				.encodeToString("too-short".getBytes(StandardCharsets.UTF_8));
		ReflectionTestUtils.setField(service, "secretKey", shortSecret);

		assertThrows(WeakKeyException.class, service::init);
	}

	@Test
	public void updateLoggedOutUsersReplacesPreviousEntries() {
		String aliceToken = this.jwtTokenService.createToken("alice", List.of(Role.USERS), Optional.empty());
		String bobToken = this.jwtTokenService.createToken("bob", List.of(Role.USERS), Optional.empty());
		String aliceUuid = uuidOf(aliceToken);
		String bobUuid = uuidOf(bobToken);

		this.jwtTokenService.updateLoggedOutUsers(
				List.of(revoked("alice", aliceUuid), revoked("bob", bobUuid)));
		assertFalse(this.jwtTokenService.validateToken(aliceToken));
		assertFalse(this.jwtTokenService.validateToken(bobToken));

		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("bob", bobUuid)));
		assertTrue(this.jwtTokenService.validateToken(aliceToken));
		assertFalse(this.jwtTokenService.validateToken(bobToken));

		this.jwtTokenService.updateLoggedOutUsers(List.of());
		assertTrue(this.jwtTokenService.validateToken(aliceToken));
		assertTrue(this.jwtTokenService.validateToken(bobToken));
	}

	@Test
	public void getTokenUserRolesWithLowercaseHeaderReturnsSubjectAndRoles() {
		String token = createValidToken();

		TokenSubjectRole result = this.jwtTokenService
				.getTokenUserRoles(Map.of(JwtUtils.AUTHORIZATION, JwtUtils.BEARER + token));

		assertEquals(USERNAME, result.subject());
		assertTrue(result.role().contains(Role.USERS.name()));
	}

	@Test
	public void getTokenUserRolesWithMissingOrNonBearerHeaderReturnsEmptyRoles() {
		TokenSubjectRole missingHeader = this.jwtTokenService.getTokenUserRoles(Map.of());
		TokenSubjectRole nonBearerHeader = this.jwtTokenService
				.getTokenUserRoles(Map.of(JwtUtils.AUTHORIZATION, "Basic abc"));

		assertNull(missingHeader.subject());
		assertNull(missingHeader.role());
		assertNull(nonBearerHeader.subject());
		assertNull(nonBearerHeader.role());
	}

	@Test
	public void getTokenUserRolesWithMalformedOrExpiredTokenThrows() {
		String expiredToken = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS),
				Optional.of(secondsAgo(120)));

		assertThrows(JwtException.class, () -> this.jwtTokenService
				.getTokenUserRoles(Map.of(JwtUtils.AUTHORIZATION, JwtUtils.BEARER + "not-a-jwt")));
		assertThrows(ExpiredJwtException.class, () -> this.jwtTokenService
				.getTokenUserRoles(Map.of(JwtUtils.AUTHORIZATION, JwtUtils.BEARER + expiredToken)));
	}

	@Test
	public void createTokenWithIssuedAtPopulatesAllClaims() {
		Date issuedAt = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(30));
		long before = System.currentTimeMillis();

		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST),
				Optional.of(issuedAt));

		long after = System.currentTimeMillis();
		Claims claims = parseClaims(token);
		assertEquals(USERNAME, claims.getSubject());
		assertEquals(issuedAt.toInstant(), claims.getIssuedAt().toInstant());
		assertEquals(issuedAt.toInstant().plusMillis(VALIDITY_IN_MILLISECONDS),
				claims.getExpiration().toInstant());
		long lastMessage = ((Number) claims.get(JwtUtils.TOKENLASTMSGKEY)).longValue();
		assertTrue(lastMessage >= before && lastMessage <= after);
		assertEquals(List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
				Map.of(JwtUtils.AUTHORITY, Role.GUEST.name())), new ArrayList<>(authClaim(token)));
		UUID.fromString(claims.get(JwtUtils.UUID, String.class));
	}

	@Test
	public void createTokenWithoutIssuedAtUsesCurrentTimeAndEmptyRoles() {
		long before = Instant.now().getEpochSecond();

		String token = this.jwtTokenService.createToken(USERNAME, List.of(), Optional.empty());

		long after = Instant.now().getEpochSecond();
		Claims claims = parseClaims(token);
		long issuedAt = claims.getIssuedAt().toInstant().getEpochSecond();
		long expiresIn = claims.getExpiration().toInstant().getEpochSecond() - issuedAt;
		assertTrue(issuedAt >= before && issuedAt <= after);
		assertEquals(VALIDITY_IN_MILLISECONDS / 1000, expiresIn);
		assertTrue(this.jwtTokenService.getAuthorities(token).isEmpty());
	}

	@Test
	public void createTokenSkipsNullRoles() {
		String token = this.jwtTokenService.createToken(USERNAME, Arrays.asList(Role.USERS, null, Role.GUEST),
				Optional.empty());

		assertEquals(List.of(Role.USERS, Role.GUEST),
				new ArrayList<>(this.jwtTokenService.getAuthorities(token)));
	}

	@Test
	public void createTokenGeneratesUniqueUuids() {
		String firstToken = createValidToken();
		String secondToken = createValidToken();

		assertNotEquals(uuidOf(firstToken), uuidOf(secondToken));
	}

	@Test
	public void refreshTokenPreservesClaimsAndExtendsValidity() {
		Date oldIssuedAt = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(30));
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST),
				Optional.of(oldIssuedAt));
		Claims oldClaims = parseClaims(token);
		long before = Instant.now().getEpochSecond();

		String refreshedToken = this.jwtTokenService.refreshToken(token);

		long after = Instant.now().getEpochSecond();
		Claims refreshedClaims = parseClaims(refreshedToken);
		assertNotEquals(token, refreshedToken);
		assertEquals(oldClaims.getSubject(), refreshedClaims.getSubject());
		assertEquals(oldClaims.get(JwtUtils.UUID, String.class), refreshedClaims.get(JwtUtils.UUID, String.class));
		assertEquals(new ArrayList<>(authClaim(token)), new ArrayList<>(authClaim(refreshedToken)));
		long issuedAt = refreshedClaims.getIssuedAt().toInstant().getEpochSecond();
		long expiresIn = refreshedClaims.getExpiration().toInstant().getEpochSecond() - issuedAt;
		assertTrue(issuedAt >= before && issuedAt <= after);
		assertEquals(VALIDITY_IN_MILLISECONDS / 1000, expiresIn);
		assertTrue(refreshedClaims.getExpiration().after(oldClaims.getExpiration()));
	}

	@Test
	public void refreshTokenRejectsMalformedToken() {
		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken("not-a-jwt"));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void refreshTokenRejectsExpiredToken() {
		String expiredToken = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS),
				Optional.of(secondsAgo(120)));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(expiredToken));

		assertInstanceOf(ExpiredJwtException.class, exception.getCause());
	}

	@Test
	public void refreshTokenRejectsWronglySignedToken() {
		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(wrongKeyToken()));

		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void refreshTokenRejectsRevokedToken() {
		String token = createValidToken();
		revoke(USERNAME, token);

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
	}

	@Test
	public void getAuthenticationWithUsersRoleReturnsAuthorities() {
		String token = createValidToken();

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertInstanceOf(UsernamePasswordAuthenticationToken.class, authentication);
		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertEquals(List.of(Role.USERS.name()), authorityNames(authentication));
		assertTrue(authentication.isAuthenticated());
	}

	@Test
	public void getAuthenticationWithGuestRoleReturnsNoAuthorities() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.GUEST), Optional.empty());

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithMixedRolesUsesGuestBranch() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST),
				Optional.empty());

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithUnknownRoleUsesGuestBranch() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, "UNKNOWN")));

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithEmptyRolesReturnsEmptyAuthorities() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(), Optional.empty());

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertTrue(authentication.getAuthorities().isEmpty());
		assertTrue(authentication.isAuthenticated());
	}

	@Test
	public void getAuthenticationRejectsRevokedAndInvalidTokens() {
		String revokedToken = createValidToken();
		revoke(USERNAME, revokedToken);

		AuthenticationException revokedException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getAuthentication(revokedToken));
		AuthenticationException invalidException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getAuthentication("not-a-jwt"));

		assertEquals("Invalid JWT token", revokedException.getMessage());
		assertEquals("Expired or invalid JWT token", invalidException.getMessage());
	}

	@Test
	public void getUsernameReturnsSubject() {
		assertEquals(USERNAME, this.jwtTokenService.getUsername(createValidToken()));
	}

	@Test
	public void getUsernameRejectsInvalidTokens() {
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUsername("not-a-jwt"));
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUsername(wrongKeyToken()));
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUsername(expiredToken()));
	}

	@Test
	public void getUsernameRejectsRevokedTokenAndTokenWithoutSubject() {
		String revokedToken = createValidToken();
		revoke(USERNAME, revokedToken);
		String tokenWithoutSubject = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException revokedException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUsername(revokedToken));
		AuthenticationException missingSubjectException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUsername(tokenWithoutSubject));

		assertEquals("Invalid JWT token", revokedException.getMessage());
		assertEquals("Invalid JWT token", missingSubjectException.getMessage());
		assertNull(missingSubjectException.getCause());
	}

	@Test
	public void getUuidReturnsUuid() {
		String token = createValidToken();

		assertEquals(uuidOf(token), this.jwtTokenService.getUuid(token));
	}

	@Test
	public void getUuidRejectsRevokedToken() {
		String token = createValidToken();
		revoke(USERNAME, token);

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUuid(token));

		assertEquals("Invalid JWT token", exception.getMessage());
	}

	@Test
	public void getUuidRejectsTokenWithoutUuid() {
		String token = customToken(USERNAME, null, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUuid(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void getUuidRejectsInvalidTokens() {
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUuid("not-a-jwt"));
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUuid(wrongKeyToken()));
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUuid(expiredToken()));
		assertThrows(AuthenticationException.class, () -> this.jwtTokenService.getUuid(null));
	}

	@Test
	public void getAuthoritiesReturnsKnownRolesAndMapsUnknownRolesToGuest() {
		String knownRolesToken = this.jwtTokenService.createToken(USERNAME,
				List.of(Role.USERS, Role.GUEST, Role.USERS), Optional.empty());
		String mixedClaimsToken = customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
						Map.of(JwtUtils.AUTHORITY, "UNKNOWN"),
						Map.of()));

		assertEquals(List.of(Role.USERS, Role.GUEST, Role.USERS),
				new ArrayList<>(this.jwtTokenService.getAuthorities(knownRolesToken)));
		assertEquals(List.of(Role.USERS, Role.GUEST, Role.GUEST),
				new ArrayList<>(this.jwtTokenService.getAuthorities(mixedClaimsToken)));
	}

	@Test
	public void getAuthoritiesWithEmptyClaimReturnsEmptyCollection() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(), List.of());

		assertTrue(this.jwtTokenService.getAuthorities(token).isEmpty());
	}

	@Test
	public void getAuthoritiesRejectsRevokedAndInvalidTokens() {
		String revokedToken = createValidToken();
		revoke(USERNAME, revokedToken);

		AuthenticationException revokedException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getAuthorities(revokedToken));
		AuthenticationException invalidException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getAuthorities("not-a-jwt"));

		assertEquals("Invalid JWT token", revokedException.getMessage());
		assertEquals("Expired or invalid JWT token", invalidException.getMessage());
	}

	@Test
	public void resolveTokenFromRequestReturnsBearerToken() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(JwtUtils.AUTHORIZATION, JwtUtils.BEARER + "abc");

		assertEquals(Optional.of("abc"), this.jwtTokenService.resolveToken(request));
	}

	@Test
	public void resolveTokenFromRequestReturnsEmptyWhenHeaderIsMissingOrInvalid() {
		MockHttpServletRequest missingHeader = new MockHttpServletRequest();
		MockHttpServletRequest nonBearerHeader = new MockHttpServletRequest();
		nonBearerHeader.addHeader(JwtUtils.AUTHORIZATION, "Basic abc");

		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken(missingHeader));
		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken(nonBearerHeader));
	}

	@Test
	public void resolveTokenFromStringHandlesNullNonBearerAndBearerValues() {
		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken((String) null));
		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken("Basic abc"));
		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken("bearer abc"));
		assertEquals(Optional.empty(), this.jwtTokenService.resolveToken("Bearerabc"));
		assertEquals(Optional.of("abc"), this.jwtTokenService.resolveToken("Bearer abc"));
		assertEquals(Optional.of(""), this.jwtTokenService.resolveToken("Bearer "));
	}

	@Test
	public void userNameLogoutsCountsMatchingUsernamesIgnoringCase() {
		UUID uuid = UUID.randomUUID();
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("Alice", uuid.toString()),
				revoked("alice", UUID.randomUUID().toString()), revoked("Bob", UUID.randomUUID().toString())));

		assertEquals(2, this.jwtTokenService.userNameLogouts("ALICE"));
		assertEquals(1, this.jwtTokenService.userNameLogouts("bob"));
		assertEquals(0, this.jwtTokenService.userNameLogouts("carol"));
	}

	@Test
	public void validateTokenReturnsTrueForValidToken() {
		assertTrue(this.jwtTokenService.validateToken(createValidToken()));
	}

	@Test
	public void validateTokenReturnsFalseForRevokedTokenIgnoringUsernameCase() {
		String token = this.jwtTokenService.createToken("Alice", List.of(Role.USERS), Optional.empty());
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("alice", uuidOf(token))));

		assertFalse(this.jwtTokenService.validateToken(token));
	}

	@Test
	public void validateTokenMatchesUsernameAndUuidTogether() {
		String uuid = UUID.randomUUID().toString();
		String aliceToken = customToken("alice", uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		String otherUserToken = customToken("bob", uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		String otherUuidToken = customToken("alice", UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("ALICE", uuid)));

		assertFalse(this.jwtTokenService.validateToken(aliceToken));
		assertTrue(this.jwtTokenService.validateToken(otherUserToken));
		assertTrue(this.jwtTokenService.validateToken(otherUuidToken));
	}

	@Test
	public void validateTokenRejectsTokenWithoutSubject() {
		String token = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void validateTokenRejectsTokenWithoutUuid() {
		String token = customToken(USERNAME, null, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void validateTokenWrapsExpiredToken() {
		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(expiredToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(ExpiredJwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsMalformedToken() {
		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken("not-a-jwt"));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsWronglySignedToken() {
		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(wrongKeyToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsTamperedToken() {
		String token = createValidToken();
		String[] parts = token.split("\\.");
		char firstChar = parts[2].charAt(0);
		parts[2] = (firstChar == 'A' ? 'B' : 'A') + parts[2].substring(1);

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(String.join(".", parts)));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsNullAndEmptyTokens() {
		AuthenticationException nullToken = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(null));
		AuthenticationException emptyToken = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(""));

		assertEquals("Expired or invalid JWT token", nullToken.getMessage());
		assertInstanceOf(IllegalArgumentException.class, nullToken.getCause());
		assertEquals("Expired or invalid JWT token", emptyToken.getMessage());
		assertInstanceOf(IllegalArgumentException.class, emptyToken.getCause());
	}

	private String createValidToken() {
		return this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS), Optional.empty());
	}

	private String expiredToken() {
		return this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS), Optional.of(secondsAgo(120)));
	}

	private Date secondsAgo(long seconds) {
		return Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(seconds));
	}

	private void revoke(String username, String token) {
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked(username, uuidOf(token))));
	}

	private RevokedToken revoked(String username, String uuid) {
		return new RevokedToken(username, uuid, LocalDateTime.now());
	}

	private String uuidOf(String token) {
		return parseClaims(token).get(JwtUtils.UUID, String.class);
	}

	private Claims parseClaims(String token) {
		return Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(token).getPayload();
	}

	@SuppressWarnings("unchecked")
	private Collection<Map<String, String>> authClaim(String token) {
		return (Collection<Map<String, String>>) parseClaims(token).get(JwtUtils.TOKENAUTHKEY);
	}

	private List<String> authorityNames(Authentication authentication) {
		return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
	}

	private SecretKey signingKey() {
		return Keys.hmacShaKeyFor(Base64.getUrlDecoder().decode(SECRET));
	}

	private String wrongKeyToken() {
		SecretKey otherKey = Keys.hmacShaKeyFor(
				"abcdefghijklmnopqrstuvwxyz012345".getBytes(StandardCharsets.UTF_8));
		return Jwts.builder().subject(USERNAME).claim(JwtUtils.UUID, UUID.randomUUID().toString())
				.claim(JwtUtils.TOKENAUTHKEY, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())))
				.issuedAt(new Date()).expiration(new Date(System.currentTimeMillis() + VALIDITY_IN_MILLISECONDS))
				.signWith(otherKey, Jwts.SIG.HS256).compact();
	}

	private String customToken(String subject, String uuid, Object authorities) {
		var builder = Jwts.builder().issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + VALIDITY_IN_MILLISECONDS));
		if (subject != null) {
			builder.subject(subject);
		}
		if (uuid != null) {
			builder.claim(JwtUtils.UUID, uuid);
		}
		if (authorities != null) {
			builder.claim(JwtUtils.TOKENAUTHKEY, authorities);
		}
		return builder.signWith(signingKey(), Jwts.SIG.HS256).compact();
	}
}
