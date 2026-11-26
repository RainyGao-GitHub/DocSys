"""Check only the observed clear/auto serialization equivalence and real losses."""
import unittest
import xml.etree.ElementTree as E
from office_journey_checks import canonical, word_semantic


def shading(attributes):
    return canonical(word_semantic(E.fromstring(
        '<w:shd xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" ' + attributes + '/>')))


class ShadingSemanticsTest(unittest.TestCase):
    def test_clear_automatic_foreground(self):
        original = shading('w:val="clear" w:fill="DDEEFF"')
        self.assertEqual(original, shading('w:val="clear" w:fill="ddeeff" w:color="auto"'))
        for attributes in [
            'w:val="clear" w:fill="FF0000"',
            'w:val="solid" w:fill="DDEEFF"',
            'w:val="clear" w:fill="DDEEFF" w:color="112233"',
            'w:val="clear" w:fill="DDEEFF" w:color="auto" w:themeColor="accent1"',
            'w:val="clear" w:fill="DDEEFF" w:themeFill="accent1"',
        ]:
            with self.subTest(attributes=attributes):
                self.assertNotEqual(original, shading(attributes))

    def test_solid_foreground_is_preserved(self):
        self.assertNotEqual(shading('w:val="solid" w:color="112233"'),
                            shading('w:val="solid" w:color="445566"'))


if __name__ == '__main__':
    unittest.main()
