package pe.edu.pucp.sisrap.experimentacion.api;

import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import pe.edu.pucp.sisrap.experimentacion.aplicacion.ConsultarExperimento;
import pe.edu.pucp.sisrap.experimentacion.aplicacion.EjecutarExperimento;
import pe.edu.pucp.sisrap.experimentacion.dominio.InformeExperimento;
import pe.edu.pucp.sisrap.experimentacion.dominio.SolicitudExperimento;

@RestController
@Profile("experimentacion")
@RequestMapping("/api/experimentos")
public class ExperimentoController {
    private final EjecutarExperimento ejecutar;
    private final ConsultarExperimento consultar;
    private final AtomicBoolean ocupado = new AtomicBoolean();

    public ExperimentoController(EjecutarExperimento ejecutar, ConsultarExperimento consultar) {
        this.ejecutar = ejecutar;
        this.consultar = consultar;
    }

    @PostMapping
    public InformeExperimento ejecutar(@RequestBody SolicitudExperimento solicitud) {
        if (!ocupado.compareAndSet(false, true)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya hay un experimento ejecutándose");
        }
        try {
            return ejecutar.ejecutar(solicitud);
        } finally {
            ocupado.set(false);
        }
    }

    @GetMapping("/{id}")
    public InformeExperimento obtener(@PathVariable String id) {
        return consultar.obtener(id);
    }
}
