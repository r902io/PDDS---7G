package pe.edu.pucp.sisrap.simulacion.aplicacion;

import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import pe.edu.pucp.sisrap.control.aplicacion.GestionarControlSimulacion;
import pe.edu.pucp.sisrap.control.aplicacion.GestionarControlSimulacion.AdquisicionControl;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PaginaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.PaginaEventosSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.SnapshotSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.VentanaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaListado;
import pe.edu.pucp.sisrap.simulacion.dominio.ResultadoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.RecorridoVehiculo;
import java.util.List;
import pe.edu.pucp.sisrap.simulacion.dominio.RepositorioSimulacion;
import pe.edu.pucp.sisrap.simulacion.infraestructura.SseSimulacion;
import pe.edu.pucp.sisrap.simulacion.infraestructura.RegistroEventosSimulacion;

@Service
public class GestionarSimulacion {

    private final MotorSimulacion motor;
    private final GestionarControlSimulacion control;
    private final SseSimulacion sse;
    private final RepositorioSimulacion repositorio;
    private final RegistroEventosSimulacion registroEventos;

    public GestionarSimulacion(
            MotorSimulacion motor,
            GestionarControlSimulacion control,
            SseSimulacion sse,
            RepositorioSimulacion repositorio,
            RegistroEventosSimulacion registroEventos
    ) {
        this.motor = motor;
        this.control = control;
        this.sse = sse;
        this.repositorio = repositorio;
        this.registroEventos = registroEventos;
    }

    public ResultadoCorrida resultado(long idSimulacion) {
        return repositorio.consultarResultado(idSimulacion);
    }

    public List<RecorridoVehiculo.Resumen> recorridos(long idSimulacion) {
        return repositorio.resumirRecorridos(idSimulacion);
    }

    public RecorridoVehiculo.Detalle recorrido(long idSimulacion, String idVehiculo) {
        return repositorio.consultarRecorrido(idSimulacion, idVehiculo);
    }

    public PaginaEnvios envios(VistaListado vista, VentanaEnvios ventana, int horas, String busqueda,
                               int pagina, int tamanio) {
        return ConsultaEnvios.consultar(motor.consultarEnvios(), vista, ventana, horas, busqueda, pagina, tamanio);
    }

    public PaginaEnvios envio(long idPedido) {
        return ConsultaEnvios.consultarPedido(motor.consultarEnvios(), idPedido);
    }

    public SnapshotSimulacion estado() {
        return motor.estadoActual();
    }

    public SseEmitter eventos() {
        return sse.conectar(motor.estadoActual());
    }

    public PaginaEventosSimulacion eventosDesde(long idSimulacion, long desde,
                                                 long hasta, int limite) {
        return registroEventos.consultar(idSimulacion, desde, hasta, limite);
    }

    /**
     * El primer POST /api/simulacion/iniciar adquiere el control
     * automáticamente. No existe un paso previo de /api/control/adquirir.
     */
    public SnapshotSimulacion iniciar(
            String token,
            ConfiguracionSimulacion configuracion
    ) {

        AdquisicionControl adquisicion =
                control.adquirirParaSimulacion(token);

        try {
            return motor.iniciar(configuracion);
        } catch (RuntimeException e) {
            /*
             * Si esta llamada fue la que creó el control pero la simulación
             * no llegó a iniciar, no dejamos un propietario fantasma.
             *
             * Si la misma sesión ya era propietaria de una simulación activa,
             * no liberamos el control por un segundo intento de inicio.
             */
            if (adquisicion.adquiridoAhora()) {
                control.liberarInternamente();
            }
            throw e;
        }
    }

    public SnapshotSimulacion pausar(
            String token
    ) {
        control.verificarControladorActivo(token);
        return motor.pausar();
    }

    public SnapshotSimulacion reanudar(
            String token
    ) {
        control.verificarControladorActivo(token);
        return motor.reanudar();
    }

    public SnapshotSimulacion detener(
            String token
    ) {
        control.verificarControladorActivo(token);
        return motor.detener();
    }
}
