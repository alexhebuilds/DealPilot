package com.hmdp.guide;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Only flag opposing, unconditional clauses within one voucher revision. */
final class RuleConflict {
    private record Pair(Pattern topic, Pattern yes, Pattern no) {
        Pair(String topic, String yes, String no) {
            this(Pattern.compile(topic),Pattern.compile(yes),Pattern.compile(no));
        }
    }

    private static final List<Pair> PAIRS = List.of(
            new Pair("宠物|带狗|带猫","(?:允许|可以|可)(?:携带|带)宠物","(?:禁止|不允许|不可|不得)(?:携带|带)宠物"),
            new Pair("预约|预订|订位|订座","(?:需要|需|必须)(?:提前)?(?:预约|预订|订位|订座)",
                    "(?:无需|不用|不需要)(?:提前)?(?:预约|预订|订位|订座)"),
            new Pair("外带|带走|打包","(?:允许|可以|可|支持)外带","(?:不允许|不可|禁止|不支持)外带"),
            new Pair("叠加|一起用|同时用","(?:允许|可以|可|支持)叠加(?:使用)?","(?:禁止|不可|不支持|不得)叠加(?:使用)?")
    );

    static ArrayNode find(String rules,String question) {
        var clauses=Pattern.compile("[。；;\\n]+").splitAsStream(rules)
                .map(String::strip).filter(s->!s.isEmpty()).toList();
        var positions=new TreeSet<Integer>();
        for (Pair pair:PAIRS) {
            if (!pair.topic.matcher(question).find() && !question.matches(".*(?:规则|条款|限制).*")) continue;
            int yes=-1, no=-1;
            for (int i=0;i<clauses.size();i++) {
                String text=clauses.get(i);
                if (pair.yes.matcher(text).matches()) yes=i;
                if (pair.no.matcher(text).matches()) no=i;
            }
            if (yes>=0 && no>=0) {
                positions.add(yes);
                positions.add(no);
            }
        }
        ArrayNode hits=JsonNodeFactory.instance.arrayNode();
        for (int i:positions) hits.addObject().put("section","商户规则第"+(i+1)+"条").put("text",clauses.get(i));
        return hits;
    }
}
