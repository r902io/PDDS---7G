CREATE TABLE simulacion_evento (
    id_evento       BIGINT NOT NULL AUTO_INCREMENT,
    id_simulacion   BIGINT NOT NULL,
    tipo_evento     VARCHAR(24) NOT NULL,
    reloj_simulado  DATETIME(6) NOT NULL,
    contenido_json  LONGTEXT NOT NULL,
    creado_en       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id_evento),
    KEY idx_simulacion_evento_cursor (id_simulacion, id_evento),
    CONSTRAINT fk_evento_simulacion
        FOREIGN KEY (id_simulacion) REFERENCES simulacion (id_simulacion)
        ON DELETE CASCADE,
    CONSTRAINT chk_simulacion_evento_tipo
        CHECK (tipo_evento IN ('MOVIMIENTOS', 'ESTADO'))
);
