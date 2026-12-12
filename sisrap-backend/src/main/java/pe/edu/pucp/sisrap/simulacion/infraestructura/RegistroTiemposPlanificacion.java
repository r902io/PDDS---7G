package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Registra Ta, Sa y Sc utilizando exclusivamente tiempos de reloj real.
 *
 * <p>Ta: duracion real de la planificacion, medida con System.nanoTime().</p>
 * <p>Sa: intervalo real entre inicios consecutivos de planificaciones
 * programadas, medido con System.nanoTime().</p>
 * <p>Sc: tiempo real acumulado que el backend emplea en publicar/liberar
 * pedidos cuyo instante de llegada ya se alcanzo. Se mide alrededor de cada
 * llamada a RepositorioSimulacion.publicarPedidosHasta() y se acumula entre
 * dos inicios programados consecutivos. No se usa el reloj simulado para
 * calcular Ta, Sa ni Sc.</p>
 *
 * <p>El factor K y el rango temporal de los pedidos no se convierten en
 * duracion real de procesamiento: describen el avance de datos del escenario,
 * no el tiempo real que tarda el backend.</p>
 */
@Component
public final class RegistroTiemposPlanificacion {

    private static final Logger LOG = LoggerFactory.getLogger(RegistroTiemposPlanificacion.class);
    private static final ZoneId ZONA_HORARIA = ZoneId.of("America/Lima");
    private static final DateTimeFormatter FECHA_HORA_REAL =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);

    private final Path directorio;
    private final Path archivo;
    private final Map<Long, Estadisticas> taProgramada = new HashMap<>();
    private final Map<Long, Estadisticas> taExtraordinaria = new HashMap<>();
    private final Map<Long, Estadisticas> taRevisionRiesgo = new HashMap<>();
    private final Map<Long, Estadisticas> saObservado = new HashMap<>();
    private final Map<Long, Estadisticas> scConsumoReal = new HashMap<>();

    public RegistroTiemposPlanificacion(
            @Value("${SISRAP_METRICAS_DIR:resultados/tiempos-planificacion}") String directorioConfigurado) {
        String valor = directorioConfigurado == null || directorioConfigurado.isBlank()
                ? "resultados/tiempos-planificacion"
                : directorioConfigurado.trim();
        this.directorio = Path.of(valor).toAbsolutePath().normalize();
        this.archivo = this.directorio.resolve("ta-sa-sc-v3.log");
    }

    /**
     * Registra una ejecucion del planificador.
     *
     * @param scConsumoRealSegundos tiempo real acumulado en operaciones de
     *        liberacion de pedidos desde el bloque programado anterior; null
     *        para la planificacion inicial y ejecuciones no periodicas
     * @param llamadasConsumoPedidos cantidad de operaciones acumuladas dentro
     *        del bloque; sirve para auditar la medicion de Sc
     */
    public synchronized void registrar(
            Long idSimulacion,
            String escenario,
            String tipo,
            double taRealSegundos,
            double saProgramadoRealSegundos,
            Double saObservadoRealSegundos,
            Double scConsumoRealSegundos,
            long llamadasConsumoPedidos) {

        Long clave = clave(idSimulacion);
        acumularTa(clave, tipo, taRealSegundos);

        if ("PROGRAMADA".equals(tipo)) {
            if (saObservadoRealSegundos != null) {
                saObservado.computeIfAbsent(clave, ignorado -> new Estadisticas())
                        .agregar(saObservadoRealSegundos);
            }
            if (scConsumoRealSegundos != null) {
                scConsumoReal.computeIfAbsent(clave, ignorado -> new Estadisticas())
                        .agregar(scConsumoRealSegundos);
            }
        }

        StringBuilder salida = new StringBuilder(768);
        salida.append("VERSION_REGISTRO=3\n");
        salida.append("FECHA_HORA_REAL=")
                .append(FECHA_HORA_REAL.format(java.time.LocalDateTime.now(ZONA_HORARIA)))
                .append('\n');
        salida.append("ID_SIMULACION=")
                .append(idSimulacion == null ? "N/D" : idSimulacion).append('\n');
        salida.append("ESCENARIO=").append(valorSeguro(escenario)).append('\n');
        salida.append("TIPO_EJECUCION=").append(valorSeguro(tipo)).append('\n');
        salida.append("Ta_real_segundos=").append(numero(taRealSegundos)).append('\n');
        salida.append("Sa_programado_real_segundos=")
                .append(numero(saProgramadoRealSegundos)).append('\n');
        salida.append("Sa_observado_real_segundos=")
                .append(valorNumero(saObservadoRealSegundos)).append('\n');
        salida.append("Sc_consumo_real_segundos=")
                .append(valorNumero(scConsumoRealSegundos)).append('\n');
        salida.append("Sc_operaciones_liberacion_pedidos=")
                .append("PROGRAMADA".equals(tipo) ? llamadasConsumoPedidos : "N/D")
                .append('\n');
        salida.append("VALIDACION_Ta_menor_Sa=")
                .append(taRealSegundos < saProgramadoRealSegundos
                        ? "CUMPLE" : "ALERTA_Ta_MAYOR_O_IGUAL_A_Sa")
                .append('\n');
        salida.append("------------------------------------------------------------\n");

        escribir(salida.toString());
    }

    /**
     * Escribe el resumen final con duraciones exclusivamente reales.
     * El bloque parcial posterior a la ultima planificacion tambien se incorpora
     * a las estadisticas de Sc.
     */
    public synchronized void registrarResumenEscenario(
            Long idSimulacion,
            String escenario,
            String estadoFinal,
            boolean finalizacionNatural,
            double duracionRealTotalSegundos,
            double saProgramadoRealSegundos,
            long planificacionesProgramadas,
            long planificacionesExtraordinarias,
            long revisionesRiesgo,
            Double scConsumoRealPendienteSegundos,
            long llamadasConsumoPedidosPendientes) {

        Long clave = clave(idSimulacion);
        if (scConsumoRealPendienteSegundos != null) {
            scConsumoReal.computeIfAbsent(clave, ignorado -> new Estadisticas())
                    .agregar(scConsumoRealPendienteSegundos);
        }

        StringBuilder salida = new StringBuilder(1_536);
        salida.append("RESUMEN_ESCENARIO_VERSION=3\n");
        salida.append("FECHA_HORA_REAL_CIERRE=")
                .append(FECHA_HORA_REAL.format(java.time.LocalDateTime.now(ZONA_HORARIA)))
                .append('\n');
        salida.append("ID_SIMULACION=")
                .append(idSimulacion == null ? "N/D" : idSimulacion).append('\n');
        salida.append("ESCENARIO=").append(valorSeguro(escenario)).append('\n');
        salida.append("ESTADO_FINAL=").append(valorSeguro(estadoFinal)).append('\n');
        salida.append("FINALIZACION_NATURAL=").append(finalizacionNatural).append('\n');
        salida.append("DURACION_REAL_TOTAL_CORRIDA_segundos=")
                .append(numero(duracionRealTotalSegundos)).append('\n');
        salida.append("Sa_programado_real_segundos=")
                .append(numero(saProgramadoRealSegundos)).append('\n');
        salida.append("PLANIFICACIONES_PROGRAMADAS_INCLUYE_INICIAL=")
                .append(planificacionesProgramadas).append('\n');
        salida.append("PLANIFICACIONES_EXTRAORDINARIAS=")
                .append(planificacionesExtraordinarias).append('\n');
        salida.append("REVISIONES_RIESGO=").append(revisionesRiesgo).append('\n');
        salida.append("Sc_consumo_real_ultimo_bloque_parcial_segundos=")
                .append(valorNumero(scConsumoRealPendienteSegundos)).append('\n');
        salida.append("Sc_operaciones_liberacion_pedidos_ultimo_bloque_parcial=")
                .append(llamadasConsumoPedidosPendientes).append('\n');

        agregarEstadisticas(salida, "Ta_PROGRAMADA_REAL", taProgramada.get(clave));
        agregarEstadisticas(salida, "Ta_EXTRAORDINARIA_REAL", taExtraordinaria.get(clave));
        agregarEstadisticas(salida, "Ta_REVISION_RIESGO_REAL", taRevisionRiesgo.get(clave));
        agregarEstadisticas(salida, "Sa_OBSERVADO_REAL", saObservado.get(clave));
        agregarEstadisticas(salida, "Sc_CONSUMO_REAL", scConsumoReal.get(clave));

        Estadisticas ta = taProgramada.get(clave);
        boolean taMenorSa = ta == null || ta.maximo < saProgramadoRealSegundos;
        salida.append("VALIDACION_Ta_MAXIMO_menor_Sa=")
                .append(taMenorSa ? "CUMPLE" : "ALERTA_Ta_MAYOR_O_IGUAL_A_Sa")
                .append('\n');
        salida.append("NOTA_Sc=Tiempo real acumulado en operaciones de liberacion de pedidos; no es tiempo del reloj simulado.\n");
        salida.append("------------------------------------------------------------\n");

        escribir(salida.toString());
        eliminarEstadisticas(clave);
    }

    public Path obtenerArchivo() {
        return archivo;
    }

    private void escribir(String contenido) {
        try {
            Files.createDirectories(directorio);
            if (Files.notExists(archivo)) {
                Files.writeString(
                        archivo,
                        "SISRAP - REGISTRO DE TIEMPOS DE PLANIFICACION (FORMATO 3 - RELOJ REAL)\n"
                                + "Todas las duraciones Ta, Sa y Sc se expresan en segundos de reloj real.\n"
                                + "Ta = duracion real de la planificacion medida con System.nanoTime().\n"
                                + "Sa = intervalo real entre inicios programados medido con System.nanoTime().\n"
                                + "Sc = tiempo real acumulado en las operaciones que liberan/publican pedidos\n"
                                + "durante el bloque entre dos planificaciones programadas.\n"
                                + "No se utiliza el reloj simulado para calcular Ta, Sa ni Sc.\n"
                                + "============================================================\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
            }
            Files.writeString(
                    archivo,
                    contenido,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException | SecurityException e) {
            LOG.error("No se pudieron guardar las metricas reales Ta/Sa/Sc en {}", archivo, e);
        }
    }

    private void acumularTa(Long clave, String tipo, double valor) {
        Map<Long, Estadisticas> destino;
        if ("PROGRAMADA".equals(tipo) || "PROGRAMADA_INICIAL".equals(tipo)) {
            destino = taProgramada;
        } else if ("EXTRAORDINARIA".equals(tipo)) {
            destino = taExtraordinaria;
        } else if ("REVISION_RIESGO".equals(tipo)) {
            destino = taRevisionRiesgo;
        } else {
            return;
        }
        destino.computeIfAbsent(clave, ignorado -> new Estadisticas()).agregar(valor);
    }

    private static void agregarEstadisticas(
            StringBuilder salida, String nombre, Estadisticas estadisticas) {
        salida.append(nombre).append("_CANTIDAD=")
                .append(estadisticas == null ? 0 : estadisticas.cantidad).append('\n');
        salida.append(nombre).append("_PROMEDIO_segundos=")
                .append(estadisticas == null ? "N/D" : numero(estadisticas.promedio())).append('\n');
        salida.append(nombre).append("_MINIMO_segundos=")
                .append(estadisticas == null ? "N/D" : numero(estadisticas.minimo)).append('\n');
        salida.append(nombre).append("_MAXIMO_segundos=")
                .append(estadisticas == null ? "N/D" : numero(estadisticas.maximo)).append('\n');
    }

    private void eliminarEstadisticas(Long clave) {
        taProgramada.remove(clave);
        taExtraordinaria.remove(clave);
        taRevisionRiesgo.remove(clave);
        saObservado.remove(clave);
        scConsumoReal.remove(clave);
    }

    private static Long clave(Long idSimulacion) {
        return idSimulacion == null ? -1L : idSimulacion;
    }

    private static String numero(double valor) {
        return String.format(Locale.ROOT, "%.6f", valor);
    }

    private static String valorNumero(Double valor) {
        return valor == null ? "N/D" : numero(valor);
    }

    private static String valorSeguro(String valor) {
        return valor == null || valor.isBlank()
                ? "N/D"
                : valor.replace('\n', ' ').replace('\r', ' ');
    }

    private static final class Estadisticas {
        private long cantidad;
        private double total;
        private double minimo = Double.POSITIVE_INFINITY;
        private double maximo = Double.NEGATIVE_INFINITY;

        private void agregar(double valor) {
            cantidad++;
            total += valor;
            minimo = Math.min(minimo, valor);
            maximo = Math.max(maximo, valor);
        }

        private double promedio() {
            return cantidad == 0 ? 0.0 : total / cantidad;
        }
    }
}
