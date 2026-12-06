package vn.edu.ptit.library.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * Cau hinh bo dem RAM Caffeine cuc bo (khong can Redis) cho cac luong doc nhieu.
 * Moi vung cache deu gioi han so muc toi da va TTL ngan de tranh phinh RAM va giu du lieu moi.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String DEPARTMENTS = "departments";
    public static final String CATALOG_SEARCH = "catalogSearch";
    public static final String DOCUMENT_DETAILS = "documentDetails";
    public static final String SIMILAR_BOOKS = "similarBooks";
    public static final String POPULAR_DOCUMENTS = "popularDocuments";
    public static final String ANALYTICS_OVERVIEW = "analyticsOverview";

    @Bean
    public CacheManager cacheManager() {
        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                buildCache(DEPARTMENTS, 16, Duration.ofMinutes(10)),
                buildCache(CATALOG_SEARCH, 500, Duration.ofSeconds(30)),
                buildCache(DOCUMENT_DETAILS, 500, Duration.ofSeconds(30)),
                buildCache(SIMILAR_BOOKS, 500, Duration.ofMinutes(5)),
                buildCache(POPULAR_DOCUMENTS, 100, Duration.ofMinutes(2)),
                buildCache(ANALYTICS_OVERVIEW, 100, Duration.ofSeconds(60))
        ));
        return manager;
    }

    private CaffeineCache buildCache(String name, long maxSize, Duration ttl) {
        return new CaffeineCache(name, Caffeine.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(ttl)
                .build());
    }
}
