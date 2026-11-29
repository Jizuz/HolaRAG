package com.holarag.web.ingest;

import com.holarag.core.ingest.DocumentMetadataRepository;

import java.util.Optional;

/**
 * 基于权威源的文档状态查询。
 */
public class MetadataDocumentStatusReader implements DocumentStatusReader {

    private final DocumentMetadataRepository metadataRepository;

    public MetadataDocumentStatusReader(DocumentMetadataRepository metadataRepository) {
        this.metadataRepository = metadataRepository;
    }

    @Override
    public Optional<DocumentStatus> read(String docId) {
        return metadataRepository.findByDocId(docId)
                .map(metadata -> new DocumentStatus(metadata.docId(), metadata.status(),
                        metadata.statusReason(), metadata.version()));
    }
}
