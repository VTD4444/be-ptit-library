package vn.edu.ptit.library.search.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Vị trí chính xác của một từ/cụm từ khớp trong tài liệu (positional index - Lecture 8):
 * trang, đoạn, câu, vị trí từ và toạ độ để highlight trên trình đọc PDF.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TextLocationDto {

    private int page;
    // Số trang in trên sách (vd: "xii", "15") nếu PDF có page label
    private String printedPageLabel;
    // Đoạn và câu, đếm từ 1 trên toàn tài liệu
    private int paragraph;
    private int sentence;
    // Vị trí từ (bao gồm cả hai đầu) trong dòng từ chuẩn của bản số
    private int wordStart;
    private int wordEnd;
    private String text;

    // Mỗi phần tử [x0, y0, x1, y1] theo đơn vị điểm PDF, gốc toạ độ ở góc trên-trái trang;
    // chia cho pageWidth/pageHeight để ra tỷ lệ khi vẽ lên canvas
    private List<List<Double>> rects;
    private double pageWidth;
    private double pageHeight;
}
