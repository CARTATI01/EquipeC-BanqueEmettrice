package ma.cartati.issuer.card.controller;

import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.dto.PrepaidBalanceResponse;
import ma.cartati.issuer.card.service.CardConsultation;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/cards", produces = MediaType.APPLICATION_JSON_VALUE)
public class CardConsultationController {
    private final CardConsultation cards;

    public CardConsultationController(CardConsultation cards) {
        this.cards = cards;
    }

    @GetMapping("/me")
    @Operation(operationId = "get_api_cards_me", tags = "Cartes", summary = "Consulter mes cartes")
    public List<IssuedCard> myCards() {
        return cards.myCards();
    }

    @GetMapping
    @Operation(operationId = "get_api_cards", tags = "Cartes", summary = "Lister les cartes d’un client")
    public List<IssuedCard> clientCards(@RequestParam("clientId") String clientId) {
        return cards.clientCards(HttpInputs.uuid(clientId));
    }

    @GetMapping("/{id}")
    @Operation(operationId = "get_api_cards__id_", tags = "Cartes", summary = "Consulter une carte")
    public IssuedCard card(@PathVariable("id") String id) {
        return cards.card(HttpInputs.uuid(id));
    }

    @GetMapping("/{id}/prepaid-balance")
    @Operation(operationId = "get_api_cards__id__prepaid_balance", tags = "Prépayées", summary = "Consulter la provision prépayée")
    public PrepaidBalanceResponse prepaidBalance(@PathVariable("id") String id) {
        return cards.prepaidBalance(HttpInputs.uuid(id));
    }
}
