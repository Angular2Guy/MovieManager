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

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;
import javax.crypto.SecretKey;
import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;

import ch.xxx.moviemanager.domain.common.Role;
import ch.xxx.moviemanager.domain.exceptions.AuthenticationException;
import ch.xxx.moviemanager.domain.model.entity.RevokedToken;
import ch.xxx.moviemanager.domain.utils.JwtUtils;
import ch.xxx.moviemanager.domain.utils.TokenSubjectRole;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@Service
public class JwtTokenService {
	private static final Logger LOG = LoggerFactory.getLogger(JwtTokenService.class);

	public record UserNameUuid(String userName, String uuid) {
	}

	private final List<UserNameUuid> loggedOutUsers = new CopyOnWriteArrayList<>();

	@Value("${security.jwt.token.secret-key}")
	private String secretKey;

	@Value("${security.jwt.token.expire-length}")
	private long validityInMilliseconds; // 1 min

	private SecretKey jwtTokenKey;

	@PostConstruct
	public void init() {
		this.jwtTokenKey = Keys
				.hmacShaKeyFor(Base64.getUrlDecoder().decode(secretKey.getBytes(StandardCharsets.ISO_8859_1)));
	}

	public void updateLoggedOutUsers(List<RevokedToken> revokedTokens) {
		this.loggedOutUsers.clear();
		this.loggedOutUsers.addAll(revokedTokens.stream()
				.map(myRevokedToken -> new UserNameUuid(myRevokedToken.getName(), myRevokedToken.getUuid())).toList());
	}

	public TokenSubjectRole getTokenUserRoles(Map<String, String> headers) {
		return JwtUtils.getTokenUserRoles(headers, this.jwtTokenKey);
	}

	public String createToken(String username, List<Role> roles, Optional<Date> issuedAtOpt) {
		Claims claims = Jwts.claims().subject(username)
				.add(JwtUtils.TOKENAUTHKEY, roles.stream().filter(Objects::nonNull)
						.map(s -> new SimpleGrantedAuthority(s.getAuthority())).collect(Collectors.toList()))
				.add(JwtUtils.TOKENLASTMSGKEY, new Date().getTime())
				.add(JwtUtils.UUID, UUID.randomUUID().toString())
				.issuedAt(issuedAtOpt.orElseGet(Date::new))
				.expiration(new Date(issuedAtOpt.orElseGet(Date::new).getTime() + validityInMilliseconds))
				.build();
		return Jwts.builder().claims(claims).signWith(this.jwtTokenKey, Jwts.SIG.HS256).compact();
	}

	public String refreshToken(String token) {
		Claims claims = this.parseValidatedClaims(token);
		return Jwts.builder().claims(claims).issuedAt(new Date())
				.expiration(new Date(new Date().getTime() + validityInMilliseconds))
				.signWith(this.jwtTokenKey, Jwts.SIG.HS256).compact();
	}

	public Authentication getAuthentication(String token) {
		Collection<Role> authorities = this.getAuthorities(token);
		if (authorities.stream().anyMatch(role -> role.equals(Role.GUEST))) {
			return new UsernamePasswordAuthenticationToken(this.getUsername(token), null);
		}
		return new UsernamePasswordAuthenticationToken(this.getUsername(token), "", authorities);
	}

	public String getUsername(String token) {
		return this.parseValidatedClaims(token).getSubject();
	}

	public String getUuid(String token) {
		return this.parseValidatedClaims(token).get(JwtUtils.UUID, String.class);
	}

	public Collection<Role> getAuthorities(String token) {
		return this.toRoles(this.parseValidatedClaims(token));
	}

	private Claims parseValidatedClaims(String token) {
		if (!this.validateToken(token)) {
			throw new AuthenticationException("Invalid JWT token");
		}
		return this.parseClaims(token);
	}

	private Claims parseClaims(String token) {
		return Jwts.parser().verifyWith(this.jwtTokenKey).build().parseSignedClaims(token).getPayload();
	}

	@SuppressWarnings("unchecked")
	private Collection<Role> toRoles(Claims claims) {
		Collection<Map<String, String>> rolestrs = (Collection<Map<String, String>>) claims.get(JwtUtils.TOKENAUTHKEY);
		return rolestrs.stream().map(str -> Arrays.stream(Role.values())
				.filter(r -> r.name().equals(str.getOrDefault(JwtUtils.AUTHORITY, ""))).findFirst().orElse(Role.GUEST))
				.collect(Collectors.toList());
	}

	public Optional<String> resolveToken(HttpServletRequest req) {
		String bearerToken = req.getHeader(JwtUtils.AUTHORIZATION);
		Optional<String> tokenOpt = resolveToken(bearerToken);
		return tokenOpt;
	}

	public Optional<String> resolveToken(String bearerToken) {
		if (bearerToken != null && bearerToken.startsWith(JwtUtils.BEARER)) {
			return Optional.of(bearerToken.substring(JwtUtils.BEARER.length()));
		}
		return Optional.empty();
	}

	public int userNameLogouts(String userName) {
		return this.loggedOutUsers.stream().filter(myUserName -> myUserName.userName.equalsIgnoreCase(userName))
				.toList().size();
	}

	public boolean validateToken(String token) {
		try {
			Claims claims = this.parseClaims(token);
			String subject = Optional.ofNullable(claims.getSubject())
					.orElseThrow(() -> new AuthenticationException("Invalid JWT token"));
			String uuid = Optional.ofNullable(claims.get(JwtUtils.UUID, String.class))
					.orElseThrow(() -> new AuthenticationException("Invalid JWT token"));
			return this.loggedOutUsers.stream().noneMatch(
					myUserName -> subject.equalsIgnoreCase(myUserName.userName) && uuid.equals(myUserName.uuid));
		} catch (JwtException | IllegalArgumentException e) {
			throw new AuthenticationException("Expired or invalid JWT token", e);
		}
	}

}
