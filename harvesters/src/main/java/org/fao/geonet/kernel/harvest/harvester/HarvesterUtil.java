/*
 * Copyright (C) 2001-2026 Food and Agriculture Organization of the
 * United Nations (FAO-UN), United Nations World Food Programme (WFP)
 * and United Nations Environment Programme (UNEP)
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or (at
 * your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301, USA
 *
 * Contact: Jeroen Ticheler - FAO - Viale delle Terme di Caracalla 2,
 * Rome - Italy. email: geonetwork@osgeo.org
 */

package org.fao.geonet.kernel.harvest.harvester;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jeeves.server.context.ServiceContext;
import org.apache.commons.lang.StringUtils;
import org.fao.geonet.ApplicationContextHolder;
import org.fao.geonet.constants.Geonet;
import org.fao.geonet.domain.MetadataValidation;
import org.fao.geonet.domain.Pair;
import org.fao.geonet.kernel.GeonetworkDataDirectory;
import org.fao.geonet.kernel.HarvestValidationEnum;
import org.fao.geonet.kernel.datamanager.IMetadataValidator;
import org.fao.geonet.kernel.schema.MetadataSchema;
import org.fao.geonet.utils.Xml;
import org.jdom.Element;
import org.slf4j.LoggerFactory;

/**
 * Created by francois on 3/7/14.
 */
public class HarvesterUtil {
    private static org.slf4j.Logger LOGGER = LoggerFactory.getLogger(Geonet.HARVESTER);


    public static Pair<String, Map<String, Object>> parseXSLFilter(String filter) {
        String processName = filter;
        Map<String, Object> processParams = new HashMap<>();

        // Parse complex xslfilter process_name?process_param1=value&process_param2=value...
        if (filter.contains("?")) {
            String[] filterInfo = filter.split("\\?");
            processName = filterInfo[0];
            LOGGER.debug("      - XSL Filter name:{}", processName);
            if (filterInfo[1] != null) {
                String[] filterKVP = filterInfo[1].split("&");
                for (String kvp : filterKVP) {
                    String[] param = kvp.split("=");
                    if (param.length == 2) {
                        LOGGER.debug("        with param:{} = {}", param[0], param[1]);
                        processParams.put(param[0], param[1]);
                    } else {
                        LOGGER.debug("        no value for param: {}", param[0]);
                    }
                }
            }
        }
        return Pair.read(processName, processParams);
    }

    /**
     * Filter the metadata if process parameter is set and corresponding XSL transformation exists.
     */
    public static Element processMetadata(MetadataSchema metadataSchema,
                                          Element md,
                                          String processName,
                                          Map<String, Object> processParams) {
        Path filePath = ApplicationContextHolder.get().getBean(GeonetworkDataDirectory.class).getXsltConversion(processName);
        if (!Files.exists(filePath)) {
            LOGGER.info("     processing instruction not found for {} schema. metadata not filtered.",  metadataSchema.getName());
        } else {
            Element processedMetadata;
            try {
                processedMetadata = Xml.transform(md, filePath, processParams);
                LOGGER.debug("     metadata filtered.");
                md = processedMetadata;
            } catch (Exception e) {
                LOGGER.warn("     processing error ({}): {}",  processName, e.getMessage());
            }
        }
        return md;
    }

    /**
     * Validates the final record (after XSL filter, batch edits and translation) before it is stored,
     * so that each record is validated once.
     *
     * @return {@code null} when the record is rejected (counted in {@link HarvestResult#doesNotValidate}),
     * otherwise the validation rows to save with {@link #storeValidationStatus} once the record is stored
     * (empty when validation is off). Accepted invalid records are counted in {@link HarvestResult#invalidMetadata}.
     */
    public static List<MetadataValidation> validateOrRejectMetadata(ServiceContext context, Element md, String schema,
                                                               AbstractParams params, HarvestResult result) {
        HarvestValidationEnum validation = params.getValidate();
        Integer groupOwner = StringUtils.isNumeric(params.getOwnerIdGroup()) && !params.getOwnerIdGroup().isEmpty()
            ? Integer.valueOf(params.getOwnerIdGroup()) : null;
        if (validation == null || validation == HarvestValidationEnum.NOVALIDATION) {
            return Collections.emptyList();
        }
        Pair<List<MetadataValidation>, Boolean> status;
        try {
            status = context.getBean(IMetadataValidator.class)
                .validateExternalMetadataStatus(schema, md, context.getLanguage(), groupOwner);
        } catch (Exception e) {
            LOGGER.warn("Could not validate record: {}", e.getMessage());
            if (validation == HarvestValidationEnum.VALIDATEANDACCEPT) {
                return Collections.emptyList();
            }
            result.doesNotValidate++;
            return null;
        }
        if (validation.rejects(status.one(), status.two())) {
            result.doesNotValidate++;
            return null;
        }
        if (!status.two()) {
            result.invalidMetadata++;
        }
        return status.one();
    }

    /**
     * Saves the validation rows computed by {@link #validateOrRejectMetadata} for the stored record.
     * A failure is logged and does not stop the harvest.
     */
    public static void storeValidationStatus(ServiceContext context, int metadataId, List<MetadataValidation> validations) {
        if (validations == null || validations.isEmpty()) {
            return;
        }
        try {
            context.getBean(IMetadataValidator.class).saveValidationStatus(metadataId, validations);
        } catch (Exception e) {
            LOGGER.warn("Could not store validation status for record {}: {}", metadataId, e.getMessage());
        }
    }
}
