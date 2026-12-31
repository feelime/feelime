#include "feelime.h"
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(void) {
    const char *table = "ni\tni\t-\nhao\thao\t-\nhk\thao\t-\n";
    FILE *f = fopen("words.tsv","wb");
    assert(f);
    fputs("---\nname: test\n...\n你\tni\t50\n好\thao\t50\n你好\tni hao\t500\n", f);
    for (int i=0;i<80;i++) fprintf(f,"字%d\tni\t1\n",i);
    fclose(f);
    fe_source source = {"words.tsv",0,1,2};
    assert(fe_compile(&source,1,table,strlen(table),"test.fpy"));
    f = fopen("test.fpy","rb");
    assert(f);
    char data[8192];
    size_t size = fread(data,1,sizeof data,f);
    fclose(f);
    assert(!fe_open(data,7,NULL,0,0));
    assert(!fe_validate(data,size-1));
    fe_candidate c;
    for (int i=0;i<2;i++) {
        fe_session *s = fe_open(data,size,table,strlen(table),i ? FE_T9 : 0);
        assert(s);
        assert(fe_query(s,"'",1)<0);
        assert(fe_query(s,NULL,0)==0);
        assert(fe_query(s,"ni",2)>0);
        assert(fe_next(s)>0);
        assert(fe_query(s,i ? "64426":"nihao",5)>0);
        assert(fe_get(s,0,&c) && c.consumed==5 && c.bytes==strlen("你好"));
        assert(!memcmp(c.text,"你好",c.bytes));
        assert(!fe_get(s,9999,&c));
        assert(fe_query(s,"ni'hk",5)>0 && fe_get(s,0,&c) && c.consumed==5);
        fe_close(s);
    }
    fe_close(NULL);
    remove("test.fpy");
    remove("words.tsv");

    /* Exact words ranked #5..#6 must appear before partial prefixes,
     * and invalid 1-key prefixes (like 'b' -> 'ou' in Ziranma) must not
     * jump ahead of valid first-syllable prefixes. */
    {
        const char *rtbl = "ben\tben\t-\nji\tji\t-\nb\tou\t-\nbf\tben\t-\n";
        FILE *wf = fopen("rank.tsv", "wb");
        assert(wf);
        fputs("---\nname: rank\n...\n"
              "本\tben\t1000\n奔\tben\t500\n欧\tou\t2000\n"
              "本纪\tben ji\t727\n本季\tben ji\t686\n本集\tben ji\t415\n"
              "苯基\tben ji\t378\n本机\tben ji\t365\n本级\tben ji\t109\n", wf);
        fclose(wf);
        fe_source src = {"rank.tsv", 0, 1, 2};
        assert(fe_compile(&src, 1, rtbl, strlen(rtbl), "rank.fpy"));
        FILE *rf = fopen("rank.fpy", "rb");
        assert(rf);
        char rdata[8192];
        size_t rsize = fread(rdata, 1, sizeof rdata, rf);
        fclose(rf);

        /* Overlay with domain term & duplicate word */
        FILE *of = fopen("overlay.tsv", "wb");
        assert(of);
        fputs("---\nname: domain\n...\n本底\tben di\t500\n本机\tben ji\t50\n", of);
        fclose(of);
        const char *otbl = "ben\tben\t-\ndi\tdi\t-\nji\tji\t-\n";
        fe_source osrc = {"overlay.tsv", 0, 1, 2};
        assert(fe_compile(&osrc, 1, otbl, strlen(otbl), "overlay.fpy"));
        FILE *orf = fopen("overlay.fpy", "rb");
        assert(orf);
        char odata[8192];
        size_t osize = fread(odata, 1, sizeof odata, orf);
        fclose(orf);

        fe_session *s = fe_open(rdata, rsize, rtbl, strlen(rtbl), 0);
        assert(s);
        int n = fe_query(s, "bfji", 4);
        assert(n >= 8);
        /* #5 (index 4) must be 本机, #6 (index 5) must be 本级, BEFORE prefixes */
        assert(fe_get(s, 4, &c) && c.consumed == 4 && c.bytes == strlen("本机") && !memcmp(c.text, "本机", c.bytes));
        assert(fe_get(s, 5, &c) && c.consumed == 4 && c.bytes == strlen("本级") && !memcmp(c.text, "本级", c.bytes));
        /* First prefix (index 6) must be 本 (consumed=2), NOT 欧 (consumed=1) */
        assert(fe_get(s, 6, &c) && c.consumed == 2 && c.bytes == strlen("本") && !memcmp(c.text, "本", c.bytes));
        assert(fe_get(s, 7, &c) && c.consumed == 2 && c.bytes == strlen("奔") && !memcmp(c.text, "奔", c.bytes));

        /* Overlay validation + attach + query */
        assert(!fe_attach_overlay(s, odata, osize, -1.0f));
        assert(!fe_attach_overlay(s, odata, 7, 0.0f));
        assert(fe_attach_overlay(s, odata, osize, 1.5f));
        fe_close(s);

        fe_session *s2 = fe_open(rdata, rsize, otbl, strlen(otbl), 0);
        assert(s2 && fe_attach_overlay(s2, odata, osize, 1.5f));
        assert(fe_query(s2, "bendi", 5) > 0);
        assert(fe_get(s2, 0, &c) && c.consumed == 5 && c.bytes == strlen("本底") && !memcmp(c.text, "本底", c.bytes));
        /* Duplicate 本机 must not appear twice */
        int m = fe_query(s2, "benji", 5);
        int seen_benji = 0;
        for (int idx = 0; idx < m; ++idx) {
            assert(fe_get(s2, (size_t)idx, &c));
            if (c.bytes == strlen("本机") && !memcmp(c.text, "本机", c.bytes)) ++seen_benji;
        }
        assert(seen_benji == 1);
        fe_close(s2);
        remove("rank.fpy");
        remove("rank.tsv");
        remove("overlay.fpy");
        remove("overlay.tsv");
    }

    /* Domain overlay prior scale normalization: a small overlay with large weights
     * must not hijack common words in a large (>=1000-entry) base dictionary,
     * while domain terms missing from base still win #1 over composed paths. */
    {
        const char *stbl = "dao\tdao\t-\nhang\thang\t-\nshen\tshen\t-\ndu\tdu\t-\nxue\txue\t-\nxi\txi\t-\nzi\tzi\t-\n";
        FILE *bf = fopen("bigbase.tsv", "wb");
        assert(bf);
        fputs("---\nname: bigbase\n...\n"
              "导\tdao\t5000\n航\thang\t5000\n导航\tdao hang\t12000\n"
              "深\tshen\t1000\n度\tdu\t1000\n学\txue\t1000\n习\txi\t1000\n", bf);
        for (int i = 0; i < 1200; ++i) fprintf(bf, "填%d\tzi\t1\n", i);
        fclose(bf);
        fe_source bsrc = {"bigbase.tsv", 0, 1, 2};
        assert(fe_compile(&bsrc, 1, stbl, strlen(stbl), "bigbase.fpy"));

        FILE *of = fopen("smallov.tsv", "wb");
        assert(of);
        fputs("---\nname: smallov\n...\n"
              "道行\tdao hang\t50000\n"
              "深度学习\tshen du xue xi\t500\n", of);
        fclose(of);
        fe_source osrc = {"smallov.tsv", 0, 1, 2};
        assert(fe_compile(&osrc, 1, stbl, strlen(stbl), "smallov.fpy"));

        FILE *bfp = fopen("bigbase.fpy", "rb");
        assert(bfp);
        fseek(bfp, 0, SEEK_END);
        size_t bsize = (size_t)ftell(bfp);
        fseek(bfp, 0, SEEK_SET);
        char *bdata = (char *)malloc(bsize);
        assert(bdata && fread(bdata, 1, bsize, bfp) == bsize);
        fclose(bfp);

        FILE *ofp = fopen("smallov.fpy", "rb");
        assert(ofp);
        fseek(ofp, 0, SEEK_END);
        size_t osize = (size_t)ftell(ofp);
        fseek(ofp, 0, SEEK_SET);
        char *odata = (char *)malloc(osize);
        assert(odata && fread(odata, 1, osize, ofp) == osize);
        fclose(ofp);

        fe_session *s = fe_open(bdata, bsize, stbl, strlen(stbl), 0);
        assert(s && fe_attach_overlay(s, odata, osize, 1.0f));
        /* Common base word 导航 must NOT be hijacked by overlay 道行 */
        assert(fe_query(s, "daohang", 7) > 0);
        assert(fe_get(s, 0, &c) && c.bytes == strlen("导航") && !memcmp(c.text, "导航", c.bytes));
        /* Missing domain term 深度学习 MUST win #1 over composed single chars */
        assert(fe_query(s, "shenduxuexi", 11) > 0);
        assert(fe_get(s, 0, &c) && c.bytes == strlen("深度学习") && !memcmp(c.text, "深度学习", c.bytes));

        fe_close(s);
        free(bdata);
        free(odata);
        remove("bigbase.fpy");
        remove("bigbase.tsv");
        remove("smallov.fpy");
        remove("smallov.tsv");
    }
}
