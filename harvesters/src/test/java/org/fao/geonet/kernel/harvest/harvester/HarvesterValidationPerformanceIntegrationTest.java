//=============================================================================
//===	Copyright (C) 2001-2026 Food and Agriculture Organization of the
//===	United Nations (FAO-UN), United Nations World Food Programme (WFP)
//===	and United Nations Environment Programme (UNEP)
//===
//===	This program is free software; you can redistribute it and/or modify
//===	it under the terms of the GNU General Public License as published by
//===	the Free Software Foundation; either version 2 of the License, or (at
//===	your option) any later version.
//===
//===	This program is distributed in the hope that it will be useful, but
//===	WITHOUT ANY WARRANTY; without even the implied warranty of
//===	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
//===	General Public License for more details.
//===
//===	You should have received a copy of the GNU General Public License
//===	along with this program; if not, write to the Free Software
//===	Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301, USA
//===
//===	Contact: Jeroen Ticheler - FAO - Viale delle Terme di Caracalla 2,
//===	Rome - Italy. email: geonetwork@osgeo.org
//==============================================================================
package org.fao.geonet.kernel.harvest.harvester;

import static org.junit.Assume.assumeTrue;

import java.util.List;
import java.util.concurrent.TimeUnit;

import jeeves.server.context.ServiceContext;
import org.fao.geonet.domain.AbstractMetadata;
import org.fao.geonet.domain.MetadataValidation;
import org.fao.geonet.kernel.DataManager;
import org.fao.geonet.kernel.datamanager.IMetadataValidator;
import org.fao.geonet.kernel.harvest.AbstractHarvesterServiceIntegrationTest;
import org.fao.geonet.utils.Xml;
import org.jdom.Element;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;

/**
 * Measures the per-record cost of validating a harvested record once and saving its status, compared
 * with the previous validation check before insert (which stored nothing). Skipped unless {@code -Dharvester.perf=true}:
 * <pre>
 * mvn -o verify -Pit -Des.skip=true -pl harvesters -Dharvester.perf=true \
 *   -Dit.test=HarvesterValidationPerformanceIntegrationTest ...
 * </pre>
 * Results are printed to the failsafe report output; they depend on the machine and on the
 * schematron rule sets that apply.
 */
@ContextConfiguration(inheritLocations = true, locations = "classpath:harvesters-repository-test-context.xml")
public class HarvesterValidationPerformanceIntegrationTest extends AbstractHarvesterServiceIntegrationTest {

    private static final String SAMPLES = "/org/fao/geonet/kernel/harvest/harvester/webdav/";
    private static final int WARMUP = 5;
    private static final int RUNS = Integer.getInteger("harvester.perf.runs", 50);
    private static final int HARVEST_SIZE = 10_000;

    @Autowired
    private DataManager dataManager;

    private interface Step {
        void run() throws Exception;
    }

    @Test
    public void measureValidationCostPerRecord() throws Exception {
        assumeTrue("Performance measurement, run with -Dharvester.perf=true", Boolean.getBoolean("harvester.perf"));

        ServiceContext context = createServiceContext();
        loginAsAdmin(context);

        IMetadataValidator validator = context.getBean(IMetadataValidator.class);

        for (String sample : new String[]{"validMd.xml", "invalidMd.xml"}) {
            Element xml = load(sample);
            AbstractMetadata metadata = injectMetadataInDb((Element) xml.clone(), context);
            List<MetadataValidation> rows = validator.validateExternalMetadataStatus("iso19139", xml, "eng", null).one();

            double insert = measure(() -> injectMetadataInDb((Element) xml.clone(), context));
            double xsdCheck = measure(() -> quietly(() -> {
                Element md = (Element) xml.clone();
                DataManager.setNamespacePrefix(md);
                dataManager.validate("iso19139", md);
            }));
            double schematronCheck = measure(() -> quietly(() ->
                DataManager.validateExternalMetadata("iso19139", (Element) xml.clone(), context, null)));
            double validateOnce = measure(() -> validator.validateExternalMetadataStatus("iso19139", xml, "eng", null));
            double save = measure(() -> HarvesterUtil.storeValidationStatus(context, metadata.getId(), rows));

            System.out.printf("%n=== %s: average ms per record over %d runs ===%n", sample, RUNS);
            System.out.printf("insert (no index)                 %8.1f%n", insert);
            System.out.printf("old XSD check (no status)         %8.1f%n", xsdCheck);
            System.out.printf("old XSD+Schematron check          %8.1f%n", schematronCheck);
            System.out.printf("validate once (XSD + Schematron)  %8.1f%n", validateOnce);
            System.out.printf("save validation rows              %8.1f%n", save);
            System.out.printf("--- validation time for a %,d-record harvest (minutes) ---%n", HARVEST_SIZE);
            System.out.printf("XSDVALIDATION         before %6.1f  now %6.1f%n",
                minutes(xsdCheck), minutes(validateOnce + save));
            System.out.printf("SCHEMATRONVALIDATION  before %6.1f  now %6.1f%n",
                minutes(schematronCheck), minutes(validateOnce + save));
            System.out.printf("VALIDATEANDACCEPT     (new)            now %6.1f%n", minutes(validateOnce + save));
        }
    }

    private static void quietly(Step step) {
        try {
            step.run();
        } catch (Exception e) {
            // An invalid record is rejected by the check: the time spent is what matters here.
        }
    }

    private double measure(Step step) throws Exception {
        for (int i = 0; i < WARMUP; i++) {
            step.run();
        }
        long start = System.nanoTime();
        for (int i = 0; i < RUNS; i++) {
            step.run();
        }
        return (double) TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start) / 1000 / RUNS;
    }

    private static double minutes(double msPerRecord) {
        return msPerRecord * HARVEST_SIZE / 60_000;
    }

    private Element load(String fileName) throws Exception {
        return Xml.loadStream(HarvesterValidationPerformanceIntegrationTest.class.getResourceAsStream(SAMPLES + fileName));
    }
}
