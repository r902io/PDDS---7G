package pe.edu.pucp.sisrap.experimentacion.infraestructura;

import java.nio.file.Path;

import pe.edu.pucp.sisrap.experimentacion.dominio.ResultadoExperimento;
import pe.edu.pucp.sisrap.experimentacion.dominio.ResultadoExperimento.CorridaRegistrada;

/**
 * Adaptador mantenido para compatibilidad con llamadas antiguas.
 * La generación y escritura de reportes locales está deshabilitada.
 */
@Deprecated(forRemoval = false)
public final class ExportadorResultados {

    public ExportadorResultados(Path carpetaIgnorada) {
        // No se crea la carpeta ni se conserva una ruta de salida.
    }

    public void escribirInsumos(ResultadoExperimento resultado) {
        // Deshabilitado: no crear manifiestos, CSV ni TXT locales.
    }

    public void escribirResultados(ResultadoExperimento resultado, boolean detalle) {
        // Deshabilitado: no crear resúmenes, convergencia ni rutas CSV.
    }

    public void abrirCorridas() {
        // Deshabilitado: no crear corridas.csv.
    }

    public void agregarCorrida(CorridaRegistrada corrida) {
        // Deshabilitado: no anexar filas a archivos locales.
    }

    public static String resumenTexto(ResultadoExperimento resultado) {
        return "La generación de reportes locales está deshabilitada.";
    }
}
