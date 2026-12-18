package pe.edu.pucp.sisrap.pedido.api;

import pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion;

import java.util.List;
import java.time.LocalDateTime;
import java.util.NoSuchElementException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import pe.edu.pucp.sisrap.pedido.aplicacion.GestionarPedidos;
import pe.edu.pucp.sisrap.pedido.aplicacion.GestionarPedidos.CargaDuranteSimulacionException;
import pe.edu.pucp.sisrap.pedido.aplicacion.GestionarPedidos.PeriodoYaCargadoException;
import pe.edu.pucp.sisrap.pedido.aplicacion.GestionarPedidos.SesionNoValidaException;
import pe.edu.pucp.sisrap.pedido.dominio.CargaHistoricaPedidos;
import pe.edu.pucp.sisrap.pedido.dominio.EstadoPedido;
import pe.edu.pucp.sisrap.pedido.dominio.PaginaPedidos;
import pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo;
import pe.edu.pucp.sisrap.pedido.dominio.ResultadoCargaHistorica;

@RestController
@RequestMapping("/api/pedidos")
public class PedidoController {

    private final GestionarPedidos servicio;

    public PedidoController(
            GestionarPedidos servicio
    ) {
        this.servicio = servicio;
    }

    @GetMapping
    public PaginaPedidos listar(
            @RequestParam(required = false)
            Integer anio,

            @RequestParam(required = false)
            Integer mes,

            @RequestParam(required = false)
            EstadoPedido estado,

            @RequestParam(defaultValue = "0")
            int pagina,

            @RequestParam(defaultValue = "100")
            int tamanio
    ) {

        try {

            return servicio.listar(
                    anio,
                    mes,
                    estado,
                    pagina,
                    tamanio
            );

        } catch (IllegalArgumentException e) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    e.getMessage()
            );
        }
    }

    @GetMapping("/vigentes")
    public List<PedidoOperativo> vigentes(
            @RequestParam(defaultValue = "24") int entregadosUltimasHoras
    ) {
        try {
            return servicio.listarVigentes(entregadosUltimasHoras);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/{idPedido}")
    public PedidoOperativo buscar(
            @PathVariable long idPedido
    ) {

        try {

            return servicio.buscar(
                    idPedido
            );

        } catch (NoSuchElementException e) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    e.getMessage()
            );
        }
    }

    @PostMapping("/manual/lote")
    public ResponseEntity<List<PedidoOperativo>> registrarManualLote(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody PedidoManualLoteRequest solicitud) {
        try {
            if (solicitud == null || solicitud.pedidos() == null) {
                throw new IllegalArgumentException("El archivo no contiene pedidos para registrar");
            }
            List<GestionarPedidos.PedidoManualLoteItem> items = new java.util.ArrayList<>(
                    solicitud.pedidos().size());
            for (int i = 0; i < solicitud.pedidos().size(); i++) {
                PedidoManualLoteItemRequest item = solicitud.pedidos().get(i);
                if (item == null) {
                    throw new IllegalArgumentException("La fila " + (i + 1) + " está vacía");
                }
                items.add(new GestionarPedidos.PedidoManualLoteItem(
                        item.idCliente(), item.cantidadQq(), item.prioridad(), item.x(), item.y()));
            }
            List<PedidoOperativo> pedidos = servicio.registrarManualLote(
                    extraerToken(authorization), items);
            return ResponseEntity.status(HttpStatus.CREATED).body(pedidos);
        } catch (SesionNoValidaException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, e.getMessage());
        } catch (pe.edu.pucp.sisrap.simulacion.aplicacion.MotorSimulacion.ConflictoSimulacionException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    public record PedidoManualLoteRequest(List<PedidoManualLoteItemRequest> pedidos) { }

    public record PedidoManualLoteItemRequest(
            String idCliente,
            int cantidadQq,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
            int x,
            int y
    ) { }

    @PostMapping("/manual")
    public ResponseEntity<PedidoOperativo> registrarManual(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody PedidoManualRequest solicitud) {
        try {
            PedidoOperativo pedido = servicio.registrarManual(extraerToken(authorization),
                    solicitud.idCliente(), solicitud.cantidadQq(), solicitud.prioridad(),
                    solicitud.x(), solicitud.y(), solicitud.fechaLlegada());
            return ResponseEntity.status(HttpStatus.CREATED).body(pedido);
        } catch (SesionNoValidaException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, e.getMessage());
        } catch (pe.edu.pucp.sisrap.simulacion.aplicacion.MotorSimulacion.ConflictoSimulacionException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    public record PedidoManualRequest(
            String idCliente, int cantidadQq,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
            int x, int y,
            LocalDateTime fechaLlegada) { }

    @GetMapping("/cargas-historicas")
    public List<CargaHistoricaPedidos>
    listarCargasHistoricas(@RequestParam EscenarioSimulacion escenario) {

        return servicio
                .listarCargasHistoricas(escenario);
    }

    @DeleteMapping("/cargas-historicas/{huella}")
    public ResponseEntity<Void> eliminarCargaHistorica(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String huella,
            @RequestParam EscenarioSimulacion escenario) {
        try {
            servicio.eliminarCargaHistorica(extraerToken(authorization), escenario, huella);
            return ResponseEntity.noContent().build();
        } catch (SesionNoValidaException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, e.getMessage());
        } catch (CargaDuranteSimulacionException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping(
            value = "/cargas-historicas",
            consumes = "multipart/form-data"
    )
    public ResponseEntity<ResultadoCargaHistorica>
    cargarHistoricos(
            @RequestHeader(
                    value = "Authorization",
                    required = false
            )
            String authorization,

            @RequestParam EscenarioSimulacion escenario,

            @RequestPart("archivos")
            List<MultipartFile> archivos
    ) {

        String token =
                extraerToken(
                        authorization
                );

        try {

            ResultadoCargaHistorica resultado =
                    servicio.importarHistoricos(
                            token,
                            escenario,
                            archivos
                    );

            return ResponseEntity
                    .status(HttpStatus.CREATED)
                    .body(resultado);

        } catch (SesionNoValidaException e) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    e.getMessage()
            );

        } catch (CargaDuranteSimulacionException e) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    e.getMessage()
            );

        } catch (PeriodoYaCargadoException e) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    e.getMessage()
            );

        } catch (IllegalArgumentException e) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    e.getMessage()
            );
        }
    }

    private String extraerToken(
            String authorization
    ) {

        if (authorization == null
                || !authorization.startsWith("Bearer ")) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Se requiere una sesión"
            );
        }

        String token =
                authorization.substring(7).trim();

        if (token.isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Token de sesión vacío"
            );
        }

        return token;
    }
}
