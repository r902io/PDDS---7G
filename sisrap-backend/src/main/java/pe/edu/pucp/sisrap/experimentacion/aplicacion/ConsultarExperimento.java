package pe.edu.pucp.sisrap.experimentacion.aplicacion;

import pe.edu.pucp.sisrap.experimentacion.dominio.InformeExperimento;
import pe.edu.pucp.sisrap.experimentacion.dominio.RepositorioExperimento;

/** Consulta resultados experimentales conservados en la base de datos. */
public final class ConsultarExperimento {
    private final RepositorioExperimento repositorio;

    public ConsultarExperimento(RepositorioExperimento repositorio) {
        this.repositorio = repositorio;
    }

    public InformeExperimento obtener(String id) {
        return repositorio.obtener(id);
    }
}
