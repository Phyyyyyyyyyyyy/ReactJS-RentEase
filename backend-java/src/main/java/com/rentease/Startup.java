package com.rentease;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.rentease.config.AppConfig;
import com.rentease.db.Schema;
import com.rentease.domain.Bootstrap;
import com.rentease.domain.Leases;
import com.rentease.domain.Seed;
import com.rentease.media.MediaStorage;

/**
 * What the Node backend's server.js did before listening: bring the database tables up to
 * date, give old tenancies a lease, add the demo data (SEED_DEMO_DATA=true), and make sure the
 * ADMIN_USERNAME account exists. Runs before the web server accepts requests.
 */
@Component
public class Startup implements SmartInitializingSingleton {
    private static final Logger log = LoggerFactory.getLogger(Startup.class);

    private final Schema schema;
    private final AppConfig config;
    private final MediaStorage media;
    private final Leases leases;
    private final Seed seed;
    private final Bootstrap bootstrap;

    public Startup(Schema schema, AppConfig config, MediaStorage media, Leases leases, Seed seed, Bootstrap bootstrap) {
        this.schema = schema;
        this.config = config;
        this.media = media;
        this.leases = leases;
        this.seed = seed;
        this.bootstrap = bootstrap;
    }

    @Override
    public void afterSingletonsInstantiated() {
        schema.migrate();

        // Approved tenancies from before leases existed get one now.
        int added = leases.backfillLeases();
        if (added > 0) log.info("Created {} lease{} for existing tenancies.", added, added == 1 ? "" : "s");

        if (config.seedDemoData) {
            String demoPassword = config.get("DEMO_PASSWORD");
            String password = demoPassword == null || demoPassword.isEmpty() ? Seed.DEMO_PASSWORD : demoPassword;
            if (password.equals(Seed.DEMO_PASSWORD)) {
                log.warn("WARNING: demo accounts use the public demo password. Set DEMO_PASSWORD to keep them private.");
            }
            log.info("Creating demo data (SEED_DEMO_DATA=true):");
            seed.seedUsers(password, log::info);
            seed.seedProperties(password, log::info);
        }

        // ADMIN_USERNAME / ADMIN_EMAIL / ADMIN_PASSWORD: make sure that admin account exists.
        String adminStatus = bootstrap.ensureAdmin(config.get("ADMIN_USERNAME"), config.get("ADMIN_EMAIL"),
            config.get("ADMIN_PASSWORD"));
        if (adminStatus != null) log.info(adminStatus);

        if (config.debug) {
            log.warn("DEBUG is on: 500 responses include error messages.{}",
                config.onRender ? " Turn it off on the live site (remove DEBUG)." : "");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        String where = config.databaseUrl.isEmpty() ? "embedded PostgreSQL (" + config.embeddedDataDir + ")" : "PostgreSQL (DATABASE_URL)";
        log.info("RentEase API running at http://{}:{}/  (database: {})", config.host, config.port, where);
        if (media.kind().equals("supabase")) {
            log.info("Images: Supabase Storage (bucket \"{}\" at {})", config.supabaseBucket,
                java.net.URI.create(config.supabaseUrl).getHost());
        } else {
            log.info("Images: saved on this server's disk ({})", config.mediaDir);
            if (config.onRender) {
                log.warn("WARNING: Render wipes this disk on every restart and deploy, so uploaded images will disappear. "
                    + "Set SUPABASE_URL and SUPABASE_SERVICE_KEY.");
            }
        }
    }
}
