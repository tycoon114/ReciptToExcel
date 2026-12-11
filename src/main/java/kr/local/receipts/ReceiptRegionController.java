package kr.local.receipts;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;

@RestController
@RequestMapping("/api/expenses")
public class ReceiptRegionController {
    private final ReceiptRegionOcr region;
    public ReceiptRegionController(ReceiptRegionOcr region){this.region=region;}
    @PostMapping(value="/{id}/region-ocr",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ReceiptRegionOcr.Result read(@PathVariable long id,@Valid @RequestBody ReceiptRegionOcr.Selection selection){
        return region.read(id,selection);
    }
}
