package com.flashledger.user.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.config.AuthProperties;
import com.flashledger.user.domain.User;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Duration;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 令牌服务：签发与校验 Access JWT，管理 Redis 会话与可轮换的 Refresh Token。
 * <p>Access Token 只携带 userId/sessionId，不携带角色与店铺，权限仍由业务侧查询数据库。</p>
 */
@Service
public class TokenService {

    private static final String SESSION_KEY_PREFIX = "auth:session:";
    private static final String REFRESH_KEY_PREFIX = "auth:refresh:";
    private static final String USED_REFRESH_KEY_PREFIX = "auth:refresh-used:";
    private static final String USER_SESSIONS_KEY_PREFIX = "auth:user-sessions:";
    private static final int MIN_SECRET_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final DefaultRedisScript<Long> TOUCH_SCRIPT = new DefaultRedisScript<>("""
            local abs = tonumber(redis.call('HGET', KEYS[1], 'absoluteExpireAt') or '0')
            local now = tonumber(ARGV[1])
            local idle = tonumber(ARGV[2])
            if abs <= now then
                redis.call('DEL', KEYS[1])
                return 0
            end
            local ttl = math.min(idle, abs - now)
            redis.call('PEXPIRE', KEYS[1], ttl)
            return ttl
            """, Long.class);

    private static final DefaultRedisScript<Long> ROTATE_SCRIPT = new DefaultRedisScript<>("""
            local abs = tonumber(redis.call('HGET', KEYS[1], 'absoluteExpireAt') or '0')
            local now = tonumber(ARGV[1])
            local idle = tonumber(ARGV[2])
            if abs <= now then
                redis.call('DEL', KEYS[1])
                return -1
            end
            local stored = redis.call('HGET', KEYS[1], 'refreshHash')
            if stored == ARGV[3] then
                local remaining = abs - now
                local idleTtl = math.min(idle, remaining)
                redis.call('HSET', KEYS[1], 'refreshHash', ARGV[4])
                redis.call('PEXPIRE', KEYS[1], idleTtl)
                redis.call('DEL', KEYS[2])
                redis.call('SET', KEYS[3], ARGV[5], 'PX', remaining)
                redis.call('SET', KEYS[4], ARGV[5], 'PX', remaining)
                return idleTtl
            end
            if redis.call('EXISTS', KEYS[4]) == 1 then
                redis.call('DEL', KEYS[1])
                return -1
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AuthProperties properties;
    private final byte[] secretBytes;
    private final long accessTtlMs;
    private final long idleTimeoutMs;

    public TokenService(StringRedisTemplate redis, AuthProperties properties) {
        this.redis = redis;
        this.properties = properties;
        String secret = properties.getJwtSecret();
        this.secretBytes = secret == null ? null : secret.getBytes(StandardCharsets.UTF_8);
        if (this.secretBytes == null || this.secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("flashledger.auth.jwt-secret 至少需要 32 字节");
        }
        this.accessTtlMs = Duration.ofMinutes(properties.getAccessTtlMinutes()).toMillis();
        this.idleTimeoutMs = Duration.ofMinutes(properties.getIdleTimeoutMinutes()).toMillis();
    }

    /**
     * 创建新会话并签发一对令牌；管理员使用更短的会话与刷新有效期。
     */
    public TokenPair createSession(User user) {
        long now = System.currentTimeMillis();
        boolean admin = Integer.valueOf(1).equals(user.getRole());
        long sessionTtlMs = Duration.ofHours(
                admin ? properties.getAdminSessionTtlHours() : properties.getSessionTtlHours()).toMillis();
        long refreshTtlMs = Duration.ofDays(
                admin ? properties.getAdminRefreshTtlDays() : properties.getRefreshTtlDays()).toMillis();
        long absoluteExpireAt = now + sessionTtlMs;
        long refreshExpireAt = now + Math.min(refreshTtlMs, sessionTtlMs);

        String sessionId = UUID.randomUUID().toString().replace("-", "");
        String refreshToken = generateRefreshToken();
        String refreshHash = sha256Hex(refreshToken);
        String sessionKey = sessionKey(sessionId);
        String refreshKey = refreshKey(refreshHash);
        String userSessionsKey = userSessionsKey(user.getId());

        redis.opsForHash().putAll(sessionKey, Map.of(
                "userId", String.valueOf(user.getId()),
                "refreshHash", refreshHash,
                "loginAt", String.valueOf(now),
                "absoluteExpireAt", String.valueOf(absoluteExpireAt)));
        redis.expire(sessionKey, Duration.ofMillis(Math.min(idleTimeoutMs, absoluteExpireAt - now)));
        redis.opsForValue().set(refreshKey, sessionId, Duration.ofMillis(refreshExpireAt - now));
        redis.opsForSet().add(userSessionsKey, sessionId);
        redis.expire(userSessionsKey, Duration.ofMillis(Math.max(sessionTtlMs, refreshExpireAt - now)));

        String accessToken = createAccessToken(user.getId(), sessionId, now);
        return new TokenPair(accessToken, refreshToken, accessTtlMs / 1000);
    }

    /**
     * 校验 JWT 签名/过期时间并确认 Redis 会话仍有效，顺带做会话空闲续期。
     */
    public SessionInfo authenticate(String token) {
        JWTClaimsSet claims = parseAndValidate(token);
        String sessionId = claims.getClaim("sid") instanceof String sid ? sid : null;
        Long userId = parseUserId(claims.getSubject());
        if (!StringUtils.hasText(sessionId) || userId == null) {
            throw unauthorized();
        }
        String key = sessionKey(sessionId);
        Map<Object, Object> session = redis.opsForHash().entries(key);
        if (session.isEmpty()) {
            throw unauthorized();
        }
        String storedUserId = stringValue(session.get("userId"));
        if (!String.valueOf(userId).equals(storedUserId)) {
            throw unauthorized();
        }
        Long ttl = redis.execute(TOUCH_SCRIPT, List.of(key),
                String.valueOf(System.currentTimeMillis()), String.valueOf(idleTimeoutMs));
        if (ttl == null || ttl <= 0) {
            throw unauthorized();
        }
        return new SessionInfo(userId, sessionId);
    }

    /**
     * 刷新令牌：校验旧 refresh token，轮换生成新 refresh token；重复使用旧令牌会撤销整条会话。
     */
    public RefreshResult refresh(String refreshToken) {
        if (!StringUtils.hasText(refreshToken)) {
            throw unauthorized();
        }
        String oldHash = sha256Hex(refreshToken);
        String oldKey = refreshKey(oldHash);
        String sessionId = redis.opsForValue().get(oldKey);
        if (!StringUtils.hasText(sessionId)) {
            String usedSession = redis.opsForValue().get(usedRefreshKey(oldHash));
            if (StringUtils.hasText(usedSession)) {
                revokeSession(usedSession);
            }
            throw unauthorized();
        }

        long now = System.currentTimeMillis();
        String newRefreshToken = generateRefreshToken();
        String newHash = sha256Hex(newRefreshToken);
        String key = sessionKey(sessionId);
        Long result = redis.execute(ROTATE_SCRIPT,
                List.of(key, oldKey, refreshKey(newHash), usedRefreshKey(oldHash)),
                String.valueOf(now), String.valueOf(idleTimeoutMs), oldHash, newHash, sessionId);
        if (result == null || result <= 0) {
            if (result != null && result == -1) {
                revokeSession(sessionId);
            }
            throw unauthorized();
        }

        Map<Object, Object> session = redis.opsForHash().entries(key);
        Long userId = parseUserId(stringValue(session.get("userId")));
        if (session.isEmpty() || userId == null) {
            throw unauthorized();
        }
        String accessToken = createAccessToken(userId, sessionId, now);
        return new RefreshResult(userId, new TokenPair(accessToken, newRefreshToken, accessTtlMs / 1000));
    }

    /**
     * 登出：撤销 Access Token 对应的会话及当前 refresh token。
     */
    public void logout(String accessToken) {
        JWTClaimsSet claims = parseAndValidate(accessToken);
        String sessionId = claims.getClaim("sid") instanceof String sid ? sid : null;
        if (StringUtils.hasText(sessionId)) {
            revokeSession(sessionId);
        }
    }

    /**
     * 撤销用户全部会话，用于停用账号、改绑店铺等场景。
     */
    public void revokeAll(Long userId) {
        if (userId == null) {
            return;
        }
        String userSessionsKey = userSessionsKey(userId);
        Set<String> sessionIds = redis.opsForSet().members(userSessionsKey);
        if (sessionIds != null) {
            for (String sessionId : sessionIds) {
                revokeSession(sessionId);
            }
        }
        redis.delete(userSessionsKey);
    }

    private void revokeSession(String sessionId) {
        String key = sessionKey(sessionId);
        Map<Object, Object> session = redis.opsForHash().entries(key);
        if (session.isEmpty()) {
            return;
        }
        String refreshHash = stringValue(session.get("refreshHash"));
        String userId = stringValue(session.get("userId"));
        redis.delete(key);
        if (StringUtils.hasText(refreshHash)) {
            redis.delete(refreshKey(refreshHash));
        }
        if (StringUtils.hasText(userId)) {
            try {
                redis.opsForSet().remove(userSessionsKey(Long.valueOf(userId)), sessionId);
            } catch (NumberFormatException ignored) {
                // 会话数据异常时不阻塞清理
            }
        }
    }

    private String createAccessToken(Long userId, String sessionId, long now) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(String.valueOf(userId))
                    .claim("sid", sessionId)
                    .jwtID(UUID.randomUUID().toString())
                    .issueTime(new Date(now))
                    .expirationTime(new Date(now + accessTtlMs))
                    .build();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(),
                    claims);
            jwt.sign(new MACSigner(secretBytes));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("JWT 签发失败", e);
        }
    }

    private JWTClaimsSet parseAndValidate(String token) {
        if (!StringUtils.hasText(token)) {
            throw unauthorized();
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token.trim());
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw unauthorized();
            }
            if (!jwt.verify(new MACVerifier(secretBytes))) {
                throw unauthorized();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expiration = claims.getExpirationTime();
            if (expiration == null || expiration.before(new Date())) {
                throw unauthorized();
            }
            return claims;
        } catch (ParseException | JOSEException e) {
            throw unauthorized();
        }
    }

    private Long parseUserId(String subject) {
        if (!StringUtils.hasText(subject)) {
            return null;
        }
        try {
            return Long.valueOf(subject);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BizException unauthorized() {
        return new BizException(ResultCode.UNAUTHORIZED, "登录已失效，请重新登录");
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String sessionKey(String sessionId) {
        return SESSION_KEY_PREFIX + sessionId;
    }

    private String refreshKey(String refreshHash) {
        return REFRESH_KEY_PREFIX + refreshHash;
    }

    private String usedRefreshKey(String refreshHash) {
        return USED_REFRESH_KEY_PREFIX + refreshHash;
    }

    private String userSessionsKey(Long userId) {
        return USER_SESSIONS_KEY_PREFIX + userId;
    }

    /**
     * 一对令牌：access token（JWT）与 refresh token（不透明随机串）。
     */
    public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds) {
    }

    /**
     * 校验通过的会话信息。
     */
    public record SessionInfo(Long userId, String sessionId) {
    }

    /**
     * 刷新结果：会话归属用户与轮换后的新令牌。
     */
    public record RefreshResult(Long userId, TokenPair tokens) {
    }
}
