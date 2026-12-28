package com.searchnightmare.generator;

import com.searchnightmare.domain.KeywordRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Deterministic, Zipfian-skewed marketing dataset generator simulating combinatorial
 * Google Ads Keyword Planner expansions across 8 realistic text columns + 4 numeric metrics.
 */
@Component
public class MarketingDatasetGenerator {

    private static final Logger log = LoggerFactory.getLogger(MarketingDatasetGenerator.class);

    private record ProductTemplate(
            String seedTerm,
            String categoryPath,
            String verticalSlug,
            String subcatSlug,
            String[] brands,
            String[] models,
            int baseVolume,
            int baseCpcCents
    ) {}

    private static final ProductTemplate[] PRODUCTS = {
            new ProductTemplate("zapatillas running", "Deportes > Calzado > Running > Asfalto", "deportes", "running",
                    new String[]{"Nike", "Adidas", "Asics", "New Balance", "Hoka", "Brooks", "Saucony", "Mizuno"},
                    new String[]{"Pegasus 41", "Ultraboost Light", "Gel Nimbus 26", "Fresh Foam 1080", "Clifton 9", "Ghost 16", "Triumph 22", "Wave Rider 28"},
                    18500, 95),
            new ProductTemplate("zapatillas trail", "Deportes > Calzado > Running > Trail", "deportes", "trail",
                    new String[]{"Salomon", "Hoka", "La Sportiva", "Altra", "Nike", "Brooks", "Merrell"},
                    new String[]{"Speedcross 6", "Speedgoat 6", "Bushido III", "Lone Peak 8", "Pegasus Trail 5", "Cascadia 18", "Agility Peak 5"},
                    9200, 88),
            new ProductTemplate("portatil gaming", "Tecnología > Informática > Portátiles > Gaming", "tecnologia", "portatiles-gaming",
                    new String[]{"ASUS", "MSI", "Lenovo", "HP", "Acer", "Dell", "Razer", "Gigabyte"},
                    new String[]{"ROG Strix G16", "Katana 15", "Legion Pro 5", "Omen 16", "Predator Helios", "Alienware m16", "Blade 16", "Aorus 15"},
                    24000, 165),
            new ProductTemplate("portatil ultrabook", "Tecnología > Informática > Portátiles > Ultrabooks", "tecnologia", "ultrabooks",
                    new String[]{"Apple", "Dell", "Lenovo", "HP", "ASUS", "Microsoft", "LG"},
                    new String[]{"MacBook Air M3", "XPS 14", "ThinkPad X1 Carbon", "Spectre x360", "Zenbook 14 OLED", "Surface Laptop 7", "Gram 16"},
                    31000, 185),
            new ProductTemplate("smartphone 5g", "Tecnología > Telefonía > Smartphones > Gama Alta", "tecnologia", "smartphones",
                    new String[]{"Apple", "Samsung", "Xiaomi", "Google", "OnePlus", "Motorola", "Nothing"},
                    new String[]{"iPhone 16 Pro", "Galaxy S25 Ultra", "14 Ultra", "Pixel 9 Pro", "13 Pro", "Edge 50 Ultra", "Phone 3"},
                    48000, 145),
            new ProductTemplate("auriculares cancelacion ruido", "Tecnología > Audio > Auriculares > ANC", "tecnologia", "auriculares",
                    new String[]{"Sony", "Bose", "Apple", "Sennheiser", "JBL", "Bang & Olufsen", "Bowers & Wilkins"},
                    new String[]{"WH-1000XM5", "QuietComfort Ultra", "AirPods Max", "Momentum 4", "Tour One M2", "Beoplay H95", "Px8"},
                    19500, 112),
            new ProductTemplate("aspirador sin cable", "Hogar > Pequeño Electrodoméstico > Limpieza > Aspiradores", "hogar", "aspiradores",
                    new String[]{"Dyson", "Cecotec", "Rowenta", "Bosch", "Xiaomi", "Shark", "Miele"},
                    new String[]{"V15 Detect", "Conga Rockstar 2500", "X-Force Flex 14", "Unlimited 8", "G20 Max", "Stratos Pro", "Triflex HX2"},
                    22000, 130),
            new ProductTemplate("cafetera superautomatica", "Hogar > Cocina > Café > Superautomáticas", "hogar", "cafeteras",
                    new String[]{"DeLonghi", "Philips", "Krups", "Jura", "Siemens", "Melitta", "Cecotec"},
                    new String[]{"Magnifica Evo", "LatteGo 5400", "Evidence Plus", "E8 Piano", "EQ6 Plus", "Barista TS", "Cremmaet Compact"},
                    16000, 140),
            new ProductTemplate("freidora de aire", "Hogar > Cocina > Pequeño Electrodoméstico > Airfryer", "hogar", "airfryer",
                    new String[]{"Cosori", "Ninja", "Philips", "Cecotec", "Xiaomi", "Tefal", "Moulinex"},
                    new String[]{"Dual Blaze 6.4L", "Foodi Max Dual", "Airfryer Combi 7000", "Cecofry Full Inox", "Smart Air Fryer 6.5L", "Easy Fry XXL", "EZ8018"},
                    35000, 92),
            new ProductTemplate("hotel todo incluido", "Viajes > Alojamiento > Hoteles > Resort", "viajes", "hoteles",
                    new String[]{"Meliá", "RIU", "Barceló", "Iberostar", "NH Hotels", "Hilton", "Marriott", "Palladium"},
                    new String[]{"Gran Resort 5*", "Palace Beachfront", "Adults Only Spa", "Family Club", "Boutique Urbano", "Deluxe Suite", "Golf & Spa"},
                    42000, 210),
            new ProductTemplate("vuelos baratos", "Viajes > Transporte > Vuelos > Escapadas", "viajes", "vuelos",
                    new String[]{"Iberia", "Vueling", "Ryanair", "Air Europa", "Lufthansa", "KLM", "EasyJet"},
                    new String[]{"Directo Fin Semana", "Ida y Vuelta Flex", "Oferta Flash", "Tarifa Optima", "Escapada Puente", "Last Minute"},
                    65000, 175),
            new ProductTemplate("seguro de coche", "Finanzas > Seguros > Automóvil > Todo Riesgo", "finanzas", "seguros-coche",
                    new String[]{"Mapfre", "Mutua Madrileña", "Allianz", "AXA", "Línea Directa", "Verti", "Pelayo", "Zurich"},
                    new String[]{"Todo Riesgo Sin Franquicia", "Terceros Ampliado", "Eco Híbrido", "Joven Conductor", "Furgoneta Pro", "Flota Empresas"},
                    38000, 480),
            new ProductTemplate("hipoteca fija", "Finanzas > Banca > Préstamos > Hipotecas", "finanzas", "hipotecas",
                    new String[]{"Santander", "BBVA", "CaixaBank", "ING", "Sabadell", "Openbank", "Bankinter", "EVO"},
                    new String[]{"Tipo Fijo 30 Años", "Mixta 10 Años", "Primera Vivienda", "Subrogación Sin Comisiones", "Joven 95%", "Eficiente A+"},
                    29000, 620),
            new ProductTemplate("bicicleta electrica", "Deportes > Ciclismo > E-Bikes > Urbana", "deportes", "ebikes",
                    new String[]{"Orbea", "Specialized", "Trek", "Giant", "Cannondale", "Scott", "BH", "Canyon"},
                    new String[]{"Gain M30", "Turbo Vado SL", "Allant+ 8S", "Explore E+ Pro", "Tesoro Neo X", "Sub Cross eRIDE", "AtomX Lynx"},
                    14500, 155),
            new ProductTemplate("reloj deportivo gps", "Deportes > Electrónica > Wearables > GPS", "deportes", "relojes-gps",
                    new String[]{"Garmin", "Apple", "Suunto", "Polar", "Coros", "Huawei", "Samsung"},
                    new String[]{"Forerunner 965", "Watch Ultra 2", "Race Titanium", "Vantage V3", "Pace 3", "Watch GT 5 Pro", "Galaxy Watch Ultra"},
                    21000, 125),
            new ProductTemplate("chaqueta impermeable", "Moda > Outdoor > Abrigos > Impermeables", "moda", "outdoor",
                    new String[]{"The North Face", "Patagonia", "Columbia", "Arc'teryx", "Helly Hansen", "Salomon", "Decathlon"},
                    new String[]{"DryVent Triclimate", "Torrentshell 3L", "OutDry Extreme", "Beta LT Gore-Tex", "Crew Hooded", "Bonatti Trail", "MH500"},
                    13800, 85),
            new ProductTemplate("colchon viscoelastico", "Hogar > Descanso > Colchones > Viscoelástica", "hogar", "colchones",
                    new String[]{"Emma", "Pikolin", "Flex", "Marmon", "LoMonaco", "Sonpura", "Tempur"},
                    new String[]{"Hybrid Premium", "Normablock Confort", "Nube Visco Gel", "Original 150x190", "Royal Muelles", "Pro Plus Cool"},
                    26500, 240),
            new ProductTemplate("curso programacion java", "Educación > Tecnología > Bootcamps > Backend", "educacion", "cursos-tech",
                    new String[]{"Coursera", "Udemy", "Platzi", "Ironhack", "KeepCoding", "OpenWebinars", "Codely"},
                    new String[]{"Spring Boot Avanzado", "Microservicios Cloud", "Arquitectura Hexagonal", "Fullstack 2026", "Java 21 Virtual Threads", "Certificación OCP"},
                    11200, 310),
            new ProductTemplate("software crm empresas", "B2B > Software > Ventas > CRM", "b2b", "crm",
                    new String[]{"Salesforce", "HubSpot", "Zoho", "Pipedrive", "Microsoft Dynamics", "Monday", "Freshsales"},
                    new String[]{"Enterprise Cloud", "Pyme Starter", "Automatización Marketing", "IA Pipeline Pro", "Integración ERP", "Soporte Omnicanal"},
                    17400, 740),
            new ProductTemplate("placas solares autoconsumo", "Energía > Renovables > Solar > Residencial", "energia", "placas-solares",
                    new String[]{"Iberdrola", "Endesa", "Repsol", "Holaluz", "SunPower", "EDP", "Naturgy", "Otovo"},
                    new String[]{"Kit 5kW Con Batería", "Instalación Chalet 10kW", "Comunidad Vecinos", "Subvención NextGen", "Inversor Híbrido", "Llave en Mano"},
                    23000, 530)
    };

    private static final String[] INTENTS = {
            "comprar", "ofertas", "precio", "baratas", "mejor", "comparativa", "opiniones", "online",
            "rebajas", "outlet", "chollo", "descuento", "envio gratis", "profesional", "calidad precio",
            "segunda mano", "black friday", "cyber monday", "top 10", "guia compra", "donde comprar",
            "catalogo", "liquidacion", "financiacion", "garantia oficial", "tiendas", "review 2026"
    };

    private static final String[] MODIFIERS = {
            "", "hombre", "mujer", "unisex", "barato", "premium", "oferta hoy", "2026", "nuevo modelo",
            "envio 24h", "outlet oficial", "sin intereses", "mejor valorado", "edicion limitada",
            "pack ahorro", "con garantia", "recomendado", "original", "pro", "economico"
    };

    private static final String[] GEO_TARGETS = {
            "España > Comunidad de Madrid > Madrid",
            "España > Cataluña > Barcelona",
            "España > Comunidad Valenciana > Valencia",
            "España > Andalucía > Sevilla",
            "España > Andalucía > Málaga",
            "España > País Vasco > Bilbao",
            "España > Aragón > Zaragoza",
            "España > Galicia > A Coruña",
            "España > Región de Murcia > Murcia",
            "España > Islas Baleares > Palma de Mallorca",
            "España > Islas Canarias > Las Palmas",
            "España > Castilla y León > Valladolid",
            "España > Asturias > Oviedo",
            "España > Navarra > Pamplona",
            "España > Cantabria > Santander",
            "España > Comunidad de Madrid > Pozuelo de Alarcón",
            "España > Comunidad de Madrid > Getafe",
            "España > Cataluña > Girona",
            "España > Cataluña > Tarragona",
            "España > Andalucía > Granada",
            "España > Andalucía > Marbella",
            "España > Comunidad Valenciana > Alicante",
            "España > Galicia > Vigo",
            "España > País Vasco > San Sebastián",
            "México > Ciudad de México > CDMX",
            "México > Jalisco > Guadalajara",
            "México > Nuevo León > Monterrey",
            "Colombia > Bogotá D.C. > Bogotá",
            "Colombia > Antioquia > Medellín",
            "Argentina > Buenos Aires > Palermo",
            "Chile > Región Metropolitana > Santiago",
            "Perú > Lima > Miraflores",
            "España > Nacional > Todo el país",
            "LATAM > Internacional > Hispanoamérica"
    };

    private static final String[] CAMPAIGN_QUARTERS = {"Q1_2025", "Q2_2025", "Q3_2025", "Q4_2025", "Q1_2026", "Q2_2026", "Q3_2026", "Q4_2026"};
    private static final String[] CAMPAIGN_CHANNELS = {"SEM_Search", "Google_Shopping", "PMax", "DSA_Dynamic", "Brand_Defense", "Generic_NonBrand", "Competitor_Conquest"};
    private static final String[] CAMPAIGN_GOALS = {"Performance", "ROAS_Max", "LeadGen", "Conversion", "Retargeting", "Awareness", "BlackFriday"};
    private static final String[] CAMPAIGN_DEVICES = {"Mobile", "Desktop", "Tablet", "CrossDevice"};
    private static final String[] CAMPAIGN_REGIONS = {"ES", "ES_MAD", "ES_BCN", "LATAM", "MX", "CO", "GLOBAL"};

    private static final String[] AD_SNIPPET_TEMPLATES = {
            "Envío gratis 24h en toda la colección %s de %s. Hasta 35%% dto en modelos 2026 con devolución fácil.",
            "Compara precios de %s %s y ahorra hoy. Financiación al 0%% TAE y garantía oficial de 3 años.",
            "Oferta exclusiva online: %s %s %s con stock inmediato en %s. ¡Últimas unidades en promoción!",
            "Descubre el análisis definitivo de %s %s. Valoración 4.9/5 por más de 12.000 clientes verificados.",
            "Especialistas en %s: asesoramiento gratuito, mejor precio garantizado y soporte técnico prioritario.",
            "Liquidación de temporada en %s %s. Aprovecha nuestro cupón EXTRA15 válido solo esta semana.",
            "Cotiza tu %s con %s en menos de 2 minutos. Sin permanencia y con atención personalizada 24/7."
    };

    public Path generateCsvDataset(Path outputPath, long totalRows, int numAnalyses, long seed,
                                   Consumer<Long> progressCallback) throws IOException {
        Files.createDirectories(outputPath.getParent());
        long startNanos = System.nanoTime();
        SplittableRandom rng = new SplittableRandom(seed);

        try (BufferedWriter writer = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            writer.write(KeywordRecord.csvHeader());
            writer.newLine();

            for (long id = 1; id <= totalRows; id++) {
                int analysisId = (int) ((id - 1) % numAnalyses) + 1;
                KeywordRecord rec = generateRecord(id, analysisId, rng);
                writer.write(rec.toCsvRow());
                writer.newLine();

                if (progressCallback != null && id % 250_000 == 0) {
                    progressCallback.accept(id);
                }
            }
        }

        double elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0;
        long bytes = Files.size(outputPath);
        log.info("Generated {} rows to {} ({} MB) in {} s",
                totalRows, outputPath, String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024.0)),
                String.format(Locale.US, "%.2f", elapsedSec));
        return outputPath;
    }

    /**
     * Used by the Mock Google Ads API to expand a batch of seed keywords into
     * deterministic combinatorial KeywordRecords.
     */
    public List<KeywordRecord> expandSeeds(int analysisId, List<String> seeds, int variantsPerSeed, AtomicLong idSequence) {
        List<KeywordRecord> results = new ArrayList<>(seeds.size() * variantsPerSeed);
        for (String rawSeed : seeds) {
            String normalizedSeed = rawSeed == null ? "zapatillas running" : rawSeed.trim().toLowerCase(Locale.ROOT);
            long seedHash = fnv1a64(normalizedSeed) ^ (analysisId * 31L);
            SplittableRandom rng = new SplittableRandom(seedHash);
            ProductTemplate template = matchTemplate(normalizedSeed, rng);

            for (int v = 0; v < variantsPerSeed; v++) {
                long id = idSequence.incrementAndGet();
                results.add(generateRecordForSeed(id, analysisId, normalizedSeed, template, rng));
            }
        }
        return results;
    }

    public List<String> sampleSeedList(String preset, int count) {
        List<String> seeds = new ArrayList<>(count);
        SplittableRandom rng = new SplittableRandom(preset.hashCode() * 997L + count);
        for (int i = 0; i < count; i++) {
            ProductTemplate p = pickProductForPreset(preset, i, rng);
            String brand = p.brands[rng.nextInt(p.brands.length)];
            String intent = INTENTS[rng.nextInt(INTENTS.length)];
            String mod = MODIFIERS[rng.nextInt(MODIFIERS.length)];
            String seed = switch (i % 4) {
                case 0 -> p.seedTerm + " " + brand.toLowerCase(Locale.ROOT);
                case 1 -> intent + " " + p.seedTerm;
                case 2 -> p.seedTerm + " " + p.models[rng.nextInt(p.models.length)].toLowerCase(Locale.ROOT);
                default -> (intent + " " + p.seedTerm + " " + mod).trim();
            };
            seeds.add(seed);
        }
        return seeds;
    }

    public KeywordRecord generateRecord(long id, int analysisId, SplittableRandom rng) {
        ProductTemplate product = PRODUCTS[zipfIndex(PRODUCTS.length, rng, 0.7)];
        return generateRecordForSeed(id, analysisId, product.seedTerm, product, rng);
    }

    private KeywordRecord generateRecordForSeed(long id, int analysisId, String seedTerm,
                                                ProductTemplate product, SplittableRandom rng) {
        String brand = product.brands[zipfIndex(product.brands.length, rng, 1.15)];
        String model = product.models[zipfIndex(product.models.length, rng, 0.95)];
        String intent = INTENTS[zipfIndex(INTENTS.length, rng, 1.05)];
        String modifier = MODIFIERS[zipfIndex(MODIFIERS.length, rng, 1.1)];
        String geo = GEO_TARGETS[zipfIndex(GEO_TARGETS.length, rng, 1.2)];
        String city = extractLeafGeo(geo);

        StringBuilder kw = new StringBuilder(64);
        if (rng.nextInt(100) < 78) {
            kw.append(intent).append(' ');
        }
        kw.append(seedTerm);
        if (rng.nextInt(100) < 72) {
            kw.append(' ').append(brand.toLowerCase(Locale.ROOT));
        }
        if (rng.nextInt(100) < 42) {
            kw.append(' ').append(model.toLowerCase(Locale.ROOT));
        }
        if (!modifier.isEmpty() && rng.nextInt(100) < 55) {
            kw.append(' ').append(modifier);
        }
        if (rng.nextInt(100) < 62) {
            kw.append(' ').append(city.toLowerCase(Locale.ROOT));
        }

        String campaignTag = CAMPAIGN_QUARTERS[rng.nextInt(CAMPAIGN_QUARTERS.length)] + "_" +
                CAMPAIGN_CHANNELS[zipfIndex(CAMPAIGN_CHANNELS.length, rng, 0.9)] + "_" +
                CAMPAIGN_GOALS[zipfIndex(CAMPAIGN_GOALS.length, rng, 0.9)] + "_" +
                CAMPAIGN_REGIONS[zipfIndex(CAMPAIGN_REGIONS.length, rng, 1.1)] + "_" +
                CAMPAIGN_DEVICES[zipfIndex(CAMPAIGN_DEVICES.length, rng, 1.0)];

        String landingUrl = "https://shop.nightmare-mkt.es/" +
                product.verticalSlug + "/" +
                product.subcatSlug + "/" +
                slugify(brand) + "-" + slugify(model) +
                (rng.nextInt(100) < 35 ? "-" + slugify(city) : "");

        String template = AD_SNIPPET_TEMPLATES[rng.nextInt(AD_SNIPPET_TEMPLATES.length)];
        String adSnippet = formatSnippet(template, seedTerm, brand, model, city);

        // Log-normal-like search volume skewed realistically
        double volFactor = Math.exp(rng.nextGaussian() * 1.15);
        int searchVolume = Math.max(10, Math.min(250_000, (int) Math.round(product.baseVolume * volFactor * 0.12)));
        double cpcFactor = 0.4 + rng.nextDouble() * 1.8;
        int cpcCents = Math.max(10, Math.min(2500, (int) Math.round(product.baseCpcCents * cpcFactor)));
        double competition = Math.round((0.05 + rng.nextDouble() * 0.94) * 10000.0) / 10000.0;
        int estimatedClicks = Math.max(1, (int) Math.round(searchVolume * (0.015 + rng.nextDouble() * 0.085)));

        return new KeywordRecord(
                id,
                analysisId,
                kw.toString(),
                seedTerm,
                product.categoryPath,
                brand,
                geo,
                campaignTag,
                landingUrl,
                adSnippet,
                searchVolume,
                cpcCents,
                competition,
                estimatedClicks
        );
    }

    private ProductTemplate pickProductForPreset(String preset, int index, SplittableRandom rng) {
        if ("ecommerce".equalsIgnoreCase(preset)) {
            int[] idx = {0, 1, 2, 3, 4, 5, 6, 7, 8, 13, 14, 15, 16};
            return PRODUCTS[idx[rng.nextInt(idx.length)]];
        }
        if ("travel".equalsIgnoreCase(preset)) {
            int[] idx = {9, 10, 15};
            return PRODUCTS[idx[rng.nextInt(idx.length)]];
        }
        if ("finance".equalsIgnoreCase(preset)) {
            int[] idx = {11, 12, 18, 19};
            return PRODUCTS[idx[rng.nextInt(idx.length)]];
        }
        return PRODUCTS[(index + rng.nextInt(PRODUCTS.length)) % PRODUCTS.length];
    }

    private ProductTemplate matchTemplate(String seed, SplittableRandom rng) {
        for (ProductTemplate p : PRODUCTS) {
            if (seed.contains(p.seedTerm) || seed.contains(p.subcatSlug) || seed.contains(p.verticalSlug)) {
                return p;
            }
            for (String b : p.brands) {
                if (seed.contains(b.toLowerCase(Locale.ROOT))) {
                    return p;
                }
            }
        }
        return PRODUCTS[Math.abs(seed.hashCode()) % PRODUCTS.length];
    }

    private static int zipfIndex(int size, SplittableRandom rng, double exponent) {
        double u = rng.nextDouble();
        double skewed = Math.pow(u, exponent * 1.45);
        int idx = (int) (skewed * size);
        return Math.min(size - 1, Math.max(0, idx));
    }

    private static String extractLeafGeo(String geoPath) {
        int idx = geoPath.lastIndexOf('>');
        return idx >= 0 ? geoPath.substring(idx + 1).trim() : geoPath;
    }

    private static String slugify(String input) {
        String lower = input.toLowerCase(Locale.ROOT)
                .replace("á", "a").replace("é", "e").replace("í", "i")
                .replace("ó", "o").replace("ú", "u").replace("ñ", "n")
                .replace("ü", "u");
        StringBuilder sb = new StringBuilder(lower.length());
        boolean lastDash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                lastDash = false;
            } else if (!lastDash && !sb.isEmpty()) {
                sb.append('-');
                lastDash = true;
            }
        }
        if (!sb.isEmpty() && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    private static String formatSnippet(String template, String seed, String brand, String model, String city) {
        int placeholders = 0;
        for (int i = 0; i < template.length() - 1; i++) {
            if (template.charAt(i) == '%' && template.charAt(i + 1) == 's') {
                placeholders++;
            }
        }
        return switch (placeholders) {
            case 1 -> String.format(Locale.US, template, seed);
            case 2 -> String.format(Locale.US, template, seed, brand);
            case 3 -> String.format(Locale.US, template, seed, brand, model);
            default -> String.format(Locale.US, template, seed, brand, model, city);
        };
    }

    private static long fnv1a64(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        return h;
    }
}
